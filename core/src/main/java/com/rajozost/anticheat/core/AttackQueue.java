package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.HoldRate;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.UplinkClock;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;

/**
 * Attacks of one {@link PlayerContext} waiting for the flying packet that ends their tick, with their packet order
 * facts and fresh view, and their resolution into {@link AttackResult}s for the {@link AttackListener}s.
 */
final class AttackQueue {

    /** Attacks one client tick may hold; more are dropped ({@link #droppedAttacks()}) and the platform cancels them. */
    static final int MAX_PENDING_ATTACKS = 16;
    /** Right clicks with a hit point on a player one client tick may hold; more are not judged. */
    static final int MAX_PENDING_HIT_POINTS = 4;
    /** Points of a fresh view; a view that needs more is coarsened ({@link TrackedPlayer#freshView}). */
    private static final int MAX_FRESH_POINTS = 24;
    private static final long TICK_NANOS = 50_000_000L;

    private final PlayerContext owner;
    private final LatencyTracker latency;
    private final SelfState self;
    private final EntityTracker entities;
    private final EntityTracker mobs;
    private final GameModeTracker gameMode;
    private final ContextListeners listeners;
    private final AttackGeometry geometry = new AttackGeometry();
    private final RidingReach ridingReach;
    private final double[] hullScratch = new double[6];
    private final double[] eyeScratch = new double[2];
    private final double[] eyeBoxScratch = new double[6];
    private final AttackResult attackResult = new AttackResult();
    private final AttackResult freshResult = new AttackResult();
    /** The geometry of a hit on a fireball (AntiFireball), kept apart: other listeners see it as UNKNOWN_TARGET. */
    private final AttackResult fireballResult = new AttackResult();
    private final CalmJitter calmJitter = new CalmJitter();
    private final UplinkClock uplink = new UplinkClock();
    /** The attack that just arrived ({@link #onArrival}), dated by {@link #uplink}. */
    private long arrivalDated;

    // Attacks waiting for the end of their tick, with their packet order facts.
    private final int[] pendingTargets = new int[MAX_PENDING_ATTACKS];
    private final long[] pendingNanos = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingSwung = new boolean[MAX_PENDING_ATTACKS];
    private final boolean[] pendingAfterAction = new boolean[MAX_PENDING_ATTACKS];
    private final byte[] pendingCharge = new byte[MAX_PENDING_ATTACKS];
    private final long[] pendingAcked = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingAnswers = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingSerials = new long[MAX_PENDING_ATTACKS];
    /** The client's sneak state as it last sent it before the attack ({@link #sneakAtArrival}). */
    private final boolean[] pendingSneaking = new boolean[MAX_PENDING_ATTACKS];
    // Fresh view per pending attack (see AttackResult.freshRayDistance): x, y, z, radius per point.
    private final long[] pendingHeld = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingStalled = new boolean[MAX_PENDING_ATTACKS];
    private final long[] pendingFloor = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingWindow = new long[MAX_PENDING_ATTACKS];
    private final int[] pendingFreshCount = new int[MAX_PENDING_ATTACKS];
    /**
     * Per pending attack: the newest own transaction a client answering within the fresh view's window had answered
     * when the attack arrived, or -1 when there is no window (no floor yet).
     */
    private final long[] pendingFreshSeq = new long[MAX_PENDING_ATTACKS];
    private final double[] pendingFresh = new double[MAX_PENDING_ATTACKS * MAX_FRESH_POINTS * 4];
    private int pendingCount;
    // Right clicks on players with a hit point (INTERACT_AT) waiting for the end of their tick.
    private final HitPointResult hitPointResult = new HitPointResult();
    private final int[] hitTargets = new int[MAX_PENDING_HIT_POINTS];
    private final long[] hitNanos = new long[MAX_PENDING_HIT_POINTS];
    private final double[] hitArrivalExcess = new double[MAX_PENDING_HIT_POINTS];
    private final float[] hitPoints = new float[MAX_PENDING_HIT_POINTS * 3];
    private int hitCount;
    private long droppedAttacks;
    private long unaimedAttacks;
    /** Attacks seen so far. */
    private long attackSerial;
    /** {@link #attackSerial} when the pending attacks were last resolved or discarded. */
    private long attacksSettledThrough;
    /**
     * A 1.9+ client: its eye at an attack is the one of the sneak state it last sent. It sends every change in the tick
     * that made it, after that tick's attacks (the pose follows in the same tick, docs/CLIENT-1.9.md), and picks the next
     * tick's target with it. So the state when the attack arrived is certain, and a client that toggles sneaking between
     * its hits does not get both heights (0.35 apart from 1.14).
     */
    private boolean sneakAtArrival;

    AttackQueue(PlayerContext owner, LatencyTracker latency, SelfState self, EntityTracker entities,
                EntityTracker mobs, GameModeTracker gameMode, ContextListeners listeners) {
        this.owner = owner;
        this.latency = latency;
        this.self = self;
        this.entities = entities;
        this.mobs = mobs;
        this.gameMode = gameMode;
        this.listeners = listeners;
        this.ridingReach = new RidingReach(owner, self, entities, mobs, geometry);
    }

    /** A {@code C02} attack arrived: numbers it and dates it ({@link UplinkClock}). */
    void onArrival(long nanos) {
        attackSerial++;
        long dated = uplink.onPacketInTick(nanos);
        // Only a client that ends every tick with a flying packet keeps the tick clock.
        arrivalDated = owner.skipsTicks() ? nanos : dated;
    }

    /** An own transaction was answered with this round trip. */
    void onAnswer(long rttNanos, long nanos) {
        calmJitter.onAnswer(rttNanos, nanos);
        uplink.onAnswer(nanos, nanos - rttNanos, latency.floorNanos(nanos));
    }

    /** {@link CalmJitter#allowanceNanos}. */
    long calmAllowanceNanos(long nanos, long floor) {
        return calmJitter.allowanceNanos(nanos, floor);
    }

    /** A flying packet ended a client tick. */
    void onTick(long nanos) {
        tickDated = uplink.onTick(nanos);
    }

    /** {@link #uplink}'s date of the latest flying packet. */
    private long tickDated;
    /** Ticks on which an answer began to be held beyond the window ({@link AttackResult#heldSerial}). */
    private long heldSerial;
    private boolean heldTick;
    /** The same for {@link #holdRate}. */
    private boolean pausedTick;
    /** Whether those come more often in fights than while calm ({@link AttackResult#heldOften}). */
    private final HoldRate holdRate = new HoldRate();

    /**
     * The newest own transaction a client that answers within its window had answered by the tick whose flying packet
     * just arrived ({@link #onTick}): at least the acknowledged one.
     */
    long freshSeqAtTick(long nanos) {
        long acked = latency.ackedSequence();
        long fresh = acked;
        long floor = latency.floorNanos(nanos);
        boolean calm = calmJitter.calm(nanos);
        boolean paused = false;
        // Most ticks end here: nothing has waited longer than the smallest window.
        if (floor >= 0 && latency.oldestPendingAgeNanos(nanos) > floor + PlayerContext.freshToleranceNanos) {
            long window = window(nanos, floor);
            long dated = tickDated;
            if (dated < nanos && latency.oldestPendingAgeNanos(dated) > floor + window) {
                dated = nanos;
            }
            fresh = Math.max(acked, latency.sequenceSentBy(dated - floor - window));
            // A bad line's window forgets its calm in a long fight and falls back to the unknown one: its calm pauses
            // count from there on, not only those beyond the window it had then.
            paused = fresh > acked || calm && window > PlayerContext.unknownWindowNanos
                    && latency.sequenceSentBy(dated - floor - PlayerContext.unknownWindowNanos) > acked;
        }
        boolean held = fresh > acked;
        if (held && !heldTick) {
            heldSerial++;
        }
        holdRate.onTick(nanos, calm, paused && !pausedTick);
        pausedTick = paused;
        heldTick = held;
        return fresh;
    }

    /** How far beyond its floor round trip this client may answer now (see {@link #freshView}). */
    private long window(long nanos, long floor) {
        long calm = calmJitter.allowanceNanos(nanos, floor);
        long window = Math.max(PlayerContext.freshToleranceNanos, calm < 0
                ? PlayerContext.unknownWindowNanos : Math.min(PlayerContext.maxCalmAllowanceNanos, calm));
        if (floor > PlayerContext.highFloorNanos) {
            // A slow line: holds grow with the round trip, and more so while its own calm jitter is unknown.
            window = Math.max(window, calm < 0 ? Math.min(PlayerContext.maxCalmAllowanceNanos,
                    PlayerContext.unknownWindowNanos + (long) ((floor - PlayerContext.highFloorNanos)
                            * PlayerContext.highFloorUnknownWindowPerFloor))
                    : (long) (floor * PlayerContext.highFloorWindowPerFloor));
        }
        return window;
    }

    /** A keep-alive answer arrived: the uplink is not silent. */
    void onUplinkPacket(long nanos) {
        uplink.onPacket(nanos);
    }

    /**
     * Queues the attack that just arrived ({@link #onArrival}) until the flying packet that ends its tick. One the full
     * queue cannot hold is dropped, unless the client skips idle ticks: then {@link #judgeUnaimed} judges it. Returns
     * whether it was queued. {@code charge}: {@link AttackResult#charge}.
     */
    boolean enqueue(long nanos, int entityId, boolean swung, boolean afterEntityAction, long teleportAnswers,
                    byte charge) {
        if (pendingCount == MAX_PENDING_ATTACKS) {
            if (owner.skipsTicks()) {
                judgeUnaimed(nanos, entityId, swung, afterEntityAction, teleportAnswers, charge);
            } else {
                droppedAttacks++;
            }
            return false;
        }
        pendingTargets[pendingCount] = entityId;
        pendingNanos[pendingCount] = nanos;
        pendingSwung[pendingCount] = swung;
        pendingAfterAction[pendingCount] = afterEntityAction;
        pendingCharge[pendingCount] = charge;
        pendingAcked[pendingCount] = latency.ackedSequence();
        pendingAnswers[pendingCount] = teleportAnswers;
        pendingSerials[pendingCount] = attackSerial;
        pendingSneaking[pendingCount] = self.sneaking();
        // Only an attack on something the client was sent makes a second a fighting one: an attack on an id the server
        // never spawned for it (the server ignores it) would keep every second "fighting" and the calm jitter unknown.
        if (entities.get(entityId) != null || mobs.get(entityId) != null || owner.mobHulls().get(entityId) != null) {
            calmJitter.onAttack(nanos);
        }
        // Dated by the uplink clock: a hit that waited in an uplink stall was aimed with the view it had when sent.
        long dated = freshView(nanos, Math.min(nanos, arrivalDated), entityId, pendingCount);
        pendingStalled[pendingCount] = owner.answersStalled(dated);
        pendingCount++;
        return true;
    }

    /** An attack or a right click's hit point waits for the look of its tick ({@link #resolve}). */
    boolean waiting() {
        return pendingCount > 0 || hitCount > 0;
    }

    /** The swing a 1.9+ client sends after an attack arrived: it belongs to the attack queued last. */
    void markSwung() {
        if (pendingCount > 0) {
            pendingSwung[pendingCount - 1] = true;
        }
    }

    /**
     * Queues a right click on a player with its hit point ({@code C02 INTERACT_AT}) until the flying packet that ends
     * its tick, when the rotation it was aimed with is known. Clicks on anything but a tracked player are ignored.
     * {@code arrivalExcess}: ReachC's distance beyond reach at arrival ({@link #interactExcessNow}), judged with the hit
     * point. Returns whether it was queued.
     */
    boolean enqueueHitPoint(long nanos, int entityId, float x, float y, float z, double arrivalExcess) {
        if (hitCount == MAX_PENDING_HIT_POINTS || entities.get(entityId) == null) {
            return false;
        }
        hitTargets[hitCount] = entityId;
        hitNanos[hitCount] = nanos;
        hitArrivalExcess[hitCount] = arrivalExcess;
        hitPoints[hitCount * 3] = x;
        hitPoints[hitCount * 3 + 1] = y;
        hitPoints[hitCount * 3 + 2] = z;
        hitCount++;
        return true;
    }

    /**
     * Records how far the client's view was held back when attack {@code slot} arrived at {@code nanos} (dated
     * {@code dated}, see {@link UplinkClock}), and where a client with the connection's floor round trip would have
     * shown the target (see {@link AttackResult#freshRayDistance}). Returns the date the attack is judged at: its
     * arrival when the client held an answer beyond its window even at {@code dated}, as nothing in the burst then
     * shows that it was sent early (a client that holds its answers and leaves out ticks would earn the credit).
     */
    private long freshView(long nanos, long dated, int entityId, int slot) {
        pendingFreshCount[slot] = 0;
        pendingWindow[slot] = -1;
        pendingFreshSeq[slot] = -1;
        long floor = latency.floorNanos(nanos);
        pendingFloor[slot] = floor;
        if (floor < 0) {
            pendingHeld[slot] = -1;
            return nanos;
        }
        long window = window(nanos, floor);
        if (dated < nanos && latency.oldestPendingAgeNanos(dated) > floor + window) {
            dated = nanos;
        }
        pendingHeld[slot] = Math.max(0L, latency.oldestPendingAgeNanos(dated) - floor - TICK_NANOS);
        long cutoff = dated - floor - window;
        long acked = latency.ackedSequence();
        long freshSeq = latency.sequenceSentBy(cutoff);
        pendingFreshSeq[slot] = freshSeq;
        TrackedPlayer target = entities.get(entityId);
        if (target == null) {
            target = mobs.get(entityId);
        }
        if (target == null || target.degraded()) {
            return dated;
        }
        pendingWindow[slot] = window;
        if (freshSeq <= acked) {
            return dated;
        }
        long oldSeq = latency.sequenceSentBy(cutoff - PlayerContext.interpolationNanos);
        pendingFreshCount[slot] = target.freshView(freshSeq, oldSeq, oldSeq <= acked, pendingFresh,
                slot * MAX_FRESH_POINTS * 4, MAX_FRESH_POINTS);
        return dated;
    }

    /** The client's release and whether each of its ticks ends with a flying packet ({@link AttackGeometry#setVersion}). */
    void setVersion(int protocol, boolean tickEnd, int serverProtocol) {
        geometry.setVersion(protocol, tickEnd);
        sneakAtArrival = Protocols.newerThan18(protocol);
        if (serverProtocol != Protocols.V1_8) {
            geometry.nativeItems();
        }
    }

    /**
     * How far the client may hit an entity, for a pick with everything written before transaction {@code processedSeq}
     * processed (-1: what it answered). 1.8 clients: 6.0 in creative ({@code PlayerControllerMP.extendedReach}), else
     * 3.0, and ViaVersion gives newer ones the same; a modern server tells the client its reach.
     */
    private double reach(boolean legacy, long processedSeq) {
        ModernSelf modern = owner.modernSelf();
        if (modern != null) {
            return modern.entityRange(processedSeq);
        }
        return gameMode.possiblyAtPick(GameModeTracker.CREATIVE, legacy, processedSeq)
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
    }

    /**
     * The attacker's pose facts for the geometry: it may sprint (so swim) when sprinting, unknown, or stopped since
     * the last tick began (the pose follows a tick later), and it may fly with the abilities.
     */
    private void pose() {
        boolean low = maySprint();
        ModernSelf modern = owner.modernSelf();
        if (modern != null) {
            low |= modern.lowPosePossible(latency.sentSequence());
            geometry.setScale(modern.scale());
        }
        geometry.setPose(low, owner.possiblyMayFly());
        // A modern server's blocks are not looked up (CombatChecks.onAttack).
        geometry.setWorldKnown(modern == null);
    }

    private boolean maySprint() {
        return self.sprinting() || !self.sprintKnown() || self.sprintChangedWithin(1);
    }

    private void span(boolean oneTick) {
        geometry.setSpan(oneTick);
        if (!oneTick && owner.answersHideTicks()) {
            geometry.setHiddenTick();
        }
    }

    /** A modern server refuses an attack on a box farther than the reach plus this ({@code handleInteract}). */
    private static final double SERVER_REACH_BUFFER = 3.0D;
    private boolean spear;

    /** A spear was in the hand in this tick: its attacks may hit what the spear aimed at ({@code setSpear}). */
    void spear() {
        spear = true;
    }

    /**
     * How far beyond the reach a spear's ray goes, 0 without one in this tick: 4.5 blocks (6.5 in creative) and the
     * client's motion along it, at most what the last tick moved it and gravity adds. A knockback or teleport that the
     * position may not show yet can add any motion, up to what the server accepts. Above 0 with a longer reach too.
     */
    private double spearExtra(double reachLimit, long processedSeq) {
        if (!spear) {
            return 0.0D;
        }
        double range = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, false, processedSeq) ? 6.5D : 4.5D;
        return owner.pushMayBeUnseen() ? SERVER_REACH_BUFFER : Math.max(1.0E-9D,
                Math.min(SERVER_REACH_BUFFER, range - reachLimit + Math.sqrt(self.movedSq()) + 0.08D));
    }

    /**
     * Resolves every pending attack with the rotation of the flying packet that ended their tick. {@code oneTick}: the
     * span since the previous flying packet was certainly one tick ({@link AttackGeometry#setSpan}).
     */
    void resolve(float curYaw, float curPitch, boolean oneTick) {
        boolean legacy = owner.legacyClient();
        pose();
        span(oneTick);
        // The last target evaluated in this tick and its status: the attacker, the rotations and the target's branches
        // do not change within the loop, and listeners change no field but the status, so a repeat keeps r's geometry.
        TrackedPlayer evaluated = null;
        AttackResult.Status evaluatedStatus = null;
        boolean evaluatedSneaking = false;
        boolean evaluatedSwimEye = false;
        // The same for the fresh views (freshResult).
        TrackedPlayer evaluatedFresh = null;
        boolean evaluatedFreshSneaking = false;
        for (int i = 0; i < pendingCount; i++) {
            AttackResult r = attackResult;
            r.swimEye = false;
            boolean sneaking = sneakAtArrival ? pendingSneaking[i] : self.sneaking();
            boolean sneakUncertain = !sneakAtArrival && self.eyeHeightUncertain();
            long freshSeq = pendingFreshSeq[i];
            // 1.8.9 getMouseOver: 6.0 in creative (PlayerControllerMP.extendedReach), otherwise 3.0. A game-mode change
            // a client answering within the window would have processed counts as processed (review 2026-12-21: one
            // that held its answers kept creative reach or the spectator exemption for as long as it held them).
            double reachLimit = reach(legacy, freshSeq);
            geometry.setSpear(spearExtra(reachLimit, freshSeq));
            r.targetId = pendingTargets[i];
            r.serial = pendingSerials[i];
            r.arrivalNanos = pendingNanos[i];
            r.clientTick = self.tick();
            TrackedPlayer target = entities.get(pendingTargets[i]);
            r.mob = false;
            if (target == null) {
                target = mobs.get(pendingTargets[i]);
                r.mob = target != null;
            }
            MobHulls.Hull hull = target == null ? owner.mobHulls().get(pendingTargets[i]) : null;
            if (hull != null) {
                // A mob beyond the model's cap: only the box of its server positions is known (ReachB, like DEGRADED).
                r.mob = true;
                if (!hull.spawnedOnClient(latency.ackedSequence())) {
                    r.status = AttackResult.Status.NOT_ON_CLIENT;
                } else if (!self.hasPosition() || !self.hasLook() || owner.teleportedAfterPick(pendingAnswers[i])
                        || owner.pendingTeleports() > 0) {
                    r.status = AttackResult.Status.NO_ATTACKER_STATE;
                } else {
                    r.status = AttackResult.Status.DEGRADED;
                    r.minPointDistance = owner.anyRiding(pendingTargets[i]) || owner.cameraAwayThisTick() ? Double.NaN
                            : hullDistance(hull);
                }
            } else if (target == null) {
                r.status = AttackResult.Status.UNKNOWN_TARGET;
                Fireballs.Fireball fireball = owner.fireballs().get(pendingTargets[i]);
                if (fireball != null) {
                    judgeFireball(i, fireball, curYaw, curPitch, reachLimit, freshSeq);
                }
            } else if (!target.spawnedOnClient(latency.ackedSequence())) {
                // The client attacks it, so it shows it: if even a client answering within the window had answered
                // the spawn, this one holds its answers (review 2026-12-20: they kept every such hit unjudged).
                r.status = freshSeq >= 0 && target.spawnedOnClient(freshSeq) && self.hasPosition() && self.hasLook()
                        && !target.degraded() ? AttackResult.Status.HELD : AttackResult.Status.NOT_ON_CLIENT;
            } else if (!self.hasPosition() || !self.hasLook() || owner.teleportedAfterPick(pendingAnswers[i])) {
                r.status = AttackResult.Status.NO_ATTACKER_STATE;
            } else if (target.degraded()) {
                // Only the nearest point of every box the client can show is known (ReachB); NaN while the eye or the
                // target may be on a vehicle or the camera elsewhere (review 2026-12-20: degraded hits went unjudged).
                r.status = AttackResult.Status.DEGRADED;
                r.minPointDistance = owner.anyRiding(pendingTargets[i]) || owner.cameraAwayThisTick() ? Double.NaN
                        : geometry.hullPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                        sneaking, sneakUncertain, target);
            } else if (owner.pendingTeleports() > 0 && freshSeq >= 0 && owner.oldestTeleportSeq() < freshSeq) {
                // A client answers an S08 the moment it handles it, before any later attack (TCP order): an attack
                // while one waits was aimed from where the client reported itself. One that waits longer than a client
                // answering within the window would let it is held back (its C06 with the transactions after it).
                r.status = AttackResult.Status.HELD;
            } else if (owner.anyRiding(pendingTargets[i])) {
                // Judged by ReachB on where the vehicles put the riders (NaN: not boundable, not judged).
                r.status = AttackResult.Status.VEHICLE;
                r.minPointDistance = ridingReach.distance(pendingTargets[i], target);
            } else if (owner.cameraAwayThisTick()) {
                r.status = AttackResult.Status.CAMERA;
            } else if (target == evaluated && sneaking == evaluatedSneaking) {
                r.status = evaluatedStatus;
                r.swimEye = evaluatedSwimEye;
            } else {
                geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                        sneaking, sneakUncertain,
                        self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(), target, reachLimit, r);
                evaluated = target;
                evaluatedStatus = r.status;
                evaluatedSneaking = sneaking;
                evaluatedSwimEye = r.swimEye;
                r.targetId = pendingTargets[i];
                r.serial = pendingSerials[i];
                r.arrivalNanos = pendingNanos[i];
                r.clientTick = self.tick();
            }
            if (r.status == AttackResult.Status.HELD) {
                // Judged on the fresh view only (below); with none, a client within the window shows the branches.
                evaluated = null;
                if (pendingFreshCount[i] == 0) {
                    geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                            sneaking, sneakUncertain, self.yaw(), self.pitch(), curYaw, curPitch,
                            self.tickYaw(), self.tickPitch(), target, reachLimit, r);
                    r.status = AttackResult.Status.HELD;
                    r.targetId = pendingTargets[i];
                    r.serial = pendingSerials[i];
                    r.arrivalNanos = pendingNanos[i];
                    r.clientTick = self.tick();
                }
            }
            r.reachLimit = reachLimit;
            r.spectatorPossible = gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy, freshSeq);
            r.swung = pendingSwung[i];
            r.afterEntityAction = pendingAfterAction[i];
            r.charge = AttackCharge.settle(pendingCharge[i], owner.tickGap());
            r.ackedSequenceAtArrival = pendingAcked[i];
            r.teleportAnswersAtArrival = pendingAnswers[i];
            r.heldNanos = pendingHeld[i];
            r.answersStalled = pendingStalled[i];
            r.floorNanos = pendingFloor[i];
            r.windowNanos = pendingWindow[i];
            r.freshRayDistance = Double.NaN;
            r.freshPointDistance = Double.NaN;
            int fresh = pendingFreshCount[i];
            r.heldSerial = heldSerial;
            r.heldOften = holdRate.oftenerThanLine();
            r.answersHeld = freshSeq > pendingAcked[i];
            TrackedPlayer within = r.status == AttackResult.Status.OK ? target.fresh() : null;
            if (r.status == AttackResult.Status.OK && followsFresh(target)) {
                // The hit on what a client that answers within its window shows (BacktrackE).
                if (within != null) {
                    if (within != evaluatedFresh || sneaking != evaluatedFreshSneaking) {
                        freshResult.swimEye = false;
                        geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                                sneaking, sneakUncertain, self.yaw(), self.pitch(), curYaw, curPitch,
                                self.tickYaw(), self.tickPitch(), within, reachLimit, freshResult);
                        evaluatedFresh = within;
                        evaluatedFreshSneaking = sneaking;
                    }
                    r.setFresh(freshResult);
                }
                if (r.heldOften && fresh > 0 && !(r.freshRayDistance > reachLimit)) {
                    // No line explains these holds, so this one is judged by when the hit arrived, not by when the
                    // uplink clock says it was sent: a lag switch holds both ways and would be dated back every time.
                    freshDistances(r, i, fresh, sneaking, sneakUncertain, curYaw, curPitch, target);
                }
            } else if (r.status == AttackResult.Status.HELD && fresh == 0) {
                // A client within the window shows what the branches show (evaluated above): the hit is judged on them.
                r.freshAsShown();
            } else if (fresh > 0 && (r.status == AttackResult.Status.OK || r.status == AttackResult.Status.HELD)) {
                // The eye evaluate() uses: after a teleport answer and a tick without position it is the reported one
                // (review 2026-12-20: x()/y()/z() put it up to 0.03 outside the allowed ball).
                freshDistances(r, i, fresh, sneaking, sneakUncertain, curYaw, curPitch, target);
            }
            dispatch(r);
        }
        pendingCount = 0;
        spear = false;
        geometry.setSpear(0.0D);
        attacksSettledThrough = attackSerial;
        if (hitCount > 0) {
            resolveHitPoints(curYaw, curPitch);
        }
        geometry.setSpan(false);
    }

    /**
     * Attack {@code i}'s distances to its {@code fresh} points of the fresh view: without the swimming eye, and with it
     * only when the other eyes put the hit beyond reach there ({@link AttackResult#setFresh}).
     */
    private void freshDistances(AttackResult r, int i, int fresh, boolean sneaking, boolean sneakUncertain,
                                float curYaw, float curPitch, TrackedPlayer target) {
        boolean mayFly = owner.possiblyMayFly();
        geometry.setPose(false, mayFly);
        double ray = freshRay(i, fresh, sneaking, sneakUncertain, curYaw, curPitch, target);
        double point = freshPoint(i, fresh, sneaking, sneakUncertain, target);
        geometry.setPose(maySprint(), mayFly);
        if (geometry.lowPossible() && ray > r.reachLimit) {
            // Without the swimming pose only the crouching eye of a client without room to stand comes in.
            geometry.setPose(false, mayFly);
            geometry.lowEyes(SwimPose.CROUCHED);
            double crouchedRay = freshRay(i, fresh, sneaking, sneakUncertain, curYaw, curPitch, target);
            double crouchedPoint = freshPoint(i, fresh, sneaking, sneakUncertain, target);
            geometry.setPose(maySprint(), mayFly);
            geometry.lowEyes(SwimPose.LYING);
            double lowRay = freshRay(i, fresh, sneaking, sneakUncertain, curYaw, curPitch, target);
            double lowPoint = freshPoint(i, fresh, sneaking, sneakUncertain, target);
            geometry.lowEyes(SwimPose.OWN);
            r.setFresh(ray, point, crouchedRay, crouchedPoint, lowRay, lowPoint);
        } else {
            r.setFresh(ray, point, ray, point, ray, point);
        }
    }

    private double freshRay(int i, int fresh, boolean sneaking, boolean sneakUncertain, float curYaw, float curPitch,
                            TrackedPlayer target) {
        return geometry.rayDistanceToPoints(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), sneaking,
                sneakUncertain, self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(),
                pendingFresh, i * MAX_FRESH_POINTS * 4, fresh, target.halfWidth(), target.height());
    }

    private double freshPoint(int i, int fresh, boolean sneaking, boolean sneakUncertain, TrackedPlayer target) {
        return geometry.pointDistanceToPoints(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), sneaking,
                sneakUncertain, pendingFresh, i * MAX_FRESH_POINTS * 4, fresh, target.halfWidth(), target.height());
    }

    /** Whether {@link TrackedPlayer#fresh} is followed for this client's ticks and this target. */
    private boolean followsFresh(TrackedPlayer target) {
        return !owner.skipsTicks() && !target.queued();
    }

    /**
     * A hit on a fireball: one that cannot be picked at all (small fireball, wither skull) is recorded as such, a large
     * one judged like a hit on a player with the fireball's branches and pick border 1.0. Not judged while the eye or
     * the client's view is uncertain (no position or look yet, a teleport in flight, riding, another camera, idle
     * ticks that no window of flying packets bounds yet, answers held beyond the window), nor for a 1.7 client (its
     * fireball positions are not modelled).
     */
    private void judgeFireball(int i, Fireballs.Fireball fireball, float curYaw, float curPitch, double reachLimit,
                               long freshSeq) {
        if (!fireball.possiblySpawned(latency.ackedSequence())) {
            return;
        }
        if (!fireball.pickable()) {
            owner.fireballHit(fireball.type(), Double.NaN, Double.NaN, reachLimit);
            return;
        }
        // A second hit in a span of several ticks: the client's own copy may have flown off since the first.
        boolean movedByHit = fireball.ownHit() && owner.skipsTicks();
        fireball.onOwnHit();
        if (movedByHit || !fireball.possiblyShown() || owner.legacyClient() || !self.hasPosition() || !self.hasLook()
                || owner.teleportedAfterPick(pendingAnswers[i]) || owner.pendingTeleports() > 0
                || owner.anyRiding(pendingTargets[i]) || owner.cameraAwayThisTick() || !owner.skippedTicksBounded()
                || pendingStalled[i] || freshSeq > latency.ackedSequence()) {
            return;
        }
        AttackResult f = fireballResult;
        geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                sneakAtArrival ? pendingSneaking[i] : self.sneaking(), !sneakAtArrival && self.eyeHeightUncertain(),
                self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(), fireball,
                Fireballs.PICK_BORDER, reachLimit, f);
        owner.fireballHit(fireball.type(), f.reachExpansion, f.minRayDistance, reachLimit);
    }

    /** True if the next attack would not fit the queue ({@link #MAX_PENDING_ATTACKS}). */
    boolean full() {
        return pendingCount == MAX_PENDING_ATTACKS;
    }

    /**
     * Judges an attack the full queue cannot hold, of a client that skips idle ticks: a span until its next flying
     * packet may be many ticks, so it may hold more attacks than a tick does, and the rotation of the attack's tick is
     * only known when that packet comes. So it is judged now, on the nearest point in any direction
     * ({@link AttackResult.Status#UNAIMED}, ReachB), against the client's view with the ticks it may have skipped
     * since its last flying packet (the caller covers them first, {@code PlayerContext.coverSkippedTicks}). Never
     * dropped: a cheat could otherwise send sixteen attacks and then an impossible one.
     */
    private void judgeUnaimed(long nanos, int entityId, boolean swung, boolean afterEntityAction,
                              long teleportAnswers, byte charge) {
        unaimedAttacks++;
        AttackResult r = attackResult;
        r.reset();
        boolean legacy = owner.legacyClient();
        TrackedPlayer target = entities.get(entityId);
        r.mob = false;
        if (target == null) {
            target = mobs.get(entityId);
            r.mob = target != null;
        }
        if (target != null) {
            calmJitter.onAttack(nanos);
        }
        r.reachLimit = reach(legacy, -1L);
        pose();
        if (target == null) {
            r.status = AttackResult.Status.UNKNOWN_TARGET;
        } else if (!target.spawnedOnClient(latency.ackedSequence())) {
            r.status = AttackResult.Status.NOT_ON_CLIENT;
        } else if (!self.hasPosition() || !self.hasLook() || owner.pendingTeleports() > 0
                || owner.teleportedAfterPick(teleportAnswers)) {
            r.status = AttackResult.Status.NO_ATTACKER_STATE;
        } else if (owner.anyRiding(entityId)) {
            r.status = AttackResult.Status.VEHICLE;
        } else if (owner.cameraAwayThisTick()) {
            r.status = AttackResult.Status.CAMERA;
        } else if (target.degraded()) {
            r.status = AttackResult.Status.DEGRADED;
            r.minPointDistance = geometry.hullPointDistance(self.baseX(), self.baseY(), self.baseZ(),
                    self.positionExact(), self.sneaking(), self.eyeHeightUncertain(), target);
        } else {
            r.status = AttackResult.Status.UNAIMED;
            r.minPointDistance = geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(),
                    self.positionExact(), self.sneaking(), self.eyeHeightUncertain(), target);
        }
        r.targetId = entityId;
        r.serial = attackSerial;
        r.arrivalNanos = nanos;
        r.clientTick = self.tick();
        r.spectatorPossible = gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy);
        r.swung = swung;
        r.afterEntityAction = afterEntityAction;
        r.charge = AttackCharge.settle(charge, owner.tickGapAt(nanos));
        r.ackedSequenceAtArrival = latency.ackedSequence();
        r.teleportAnswersAtArrival = teleportAnswers;
        dispatch(r);
    }

    /** Hands {@code r} to every attack listener (a mob's attack as UNKNOWN_TARGET to those that do not judge mobs). */
    private void dispatch(AttackResult r) {
        java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.atomic.LongAdder[]> perf =
                Perf.detail();
        // A mob's attack is UNKNOWN_TARGET (as before mobs were tracked) to every listener that does not judge mobs.
        boolean mobAttack = r.mob;
        AttackResult.Status mobStatus = r.status;
        if (perf == null) {
            for (AttackListener listener : listeners.attack) {
                try {
                    if (mobAttack) {
                        r.status = listener.acceptsMobs() ? mobStatus : AttackResult.Status.UNKNOWN_TARGET;
                    }
                    listener.onAttack(owner, r);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        } else {
            for (AttackListener listener : listeners.attack) {
                try {
                    if (mobAttack) {
                        r.status = listener.acceptsMobs() ? mobStatus : AttackResult.Status.UNKNOWN_TARGET;
                    }
                    long t0 = System.nanoTime();
                    listener.onAttack(owner, r);
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - t0);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    /**
     * Judges the queued right clicks' hit points against the client's view of the target before this tick (entities
     * move after it) and the rotations of the tick, as an attack ({@link #resolve}), and hands them to the
     * {@link PlayerContext.InteractListener}s.
     */
    private void resolveHitPoints(float curYaw, float curPitch) {
        HitPointResult r = hitPointResult;
        for (int i = 0; i < hitCount; i++) {
            r.reset();
            int id = hitTargets[i];
            float x = hitPoints[i * 3];
            float y = hitPoints[i * 3 + 1];
            float z = hitPoints[i * 3 + 2];
            r.targetId = id;
            r.arrivalNanos = hitNanos[i];
            r.arrivalReachExcess = hitArrivalExcess[i];
            r.hitX = x;
            r.hitY = y;
            r.hitZ = z;
            r.spectatorPossible = gameMode.possibly(GameModeTracker.SPECTATOR);
            TrackedPlayer target = entities.get(id);
            if (target == null) {
                r.status = AttackResult.Status.UNKNOWN_TARGET;
            } else if (!target.spawnedOnClient(latency.ackedSequence())) {
                r.status = AttackResult.Status.NOT_ON_CLIENT;
            } else if (!self.hasPosition() || !self.hasLook() || owner.pendingTeleports() > 0) {
                r.status = AttackResult.Status.NO_ATTACKER_STATE;
            } else if (target.degraded()) {
                r.status = AttackResult.Status.DEGRADED;
            } else if (owner.anyRiding(id)) {
                r.status = AttackResult.Status.VEHICLE;
            } else if (owner.cameraAwayThisTick()) {
                r.status = AttackResult.Status.CAMERA;
            } else {
                pose();
                r.attackerPositionApproximate = !geometry.exact(self.positionExact());
                r.targetCandidates = target.branchCount();
                r.border = geometry.border();
                r.halfWidth = target.halfWidth();
                r.height = target.height();
                r.outsideBox = AttackGeometry.hitPointOutsidePlayerBox(x, y, z, r.border, r.halfWidth, r.height);
                if (r.outsideBox > 0.0D) {
                    r.movedBox = geometry.hitPointMovedBox(self.baseX(), self.baseY(), self.baseZ(),
                            self.positionExact(), self.sneaking(), self.eyeHeightUncertain(), target, x, y, z);
                }
                r.rayResidual = geometry.hitPointRayResidual(self.baseX(), self.baseY(), self.baseZ(),
                        self.positionExact(), self.sneaking(), self.eyeHeightUncertain(), self.yaw(), self.pitch(),
                        curYaw, curPitch, self.tickYaw(), self.tickPitch(), target, x, y, z);
            }
            for (PlayerContext.InteractListener listener : listeners.interact) {
                try {
                    listener.onHitPoint(owner, r);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
        hitCount = 0;
    }

    /** {@link PlayerContext#eyeHeights}. */
    int eyeHeights(double[] out) {
        pose();
        return geometry.eyeHeights(self.sneaking(), self.eyeHeightUncertain(), out);
    }

    /** {@link PlayerContext#clickFacts}, after the entities took the ticks the client may have skipped. */
    void clickFacts(AttackResult out) {
        out.reset();
        pose();
        geometry.eyeFacts(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), self.sneaking(),
                self.eyeHeightUncertain(), out);
        out.reachLimit = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, owner.legacyClient())
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
        out.prevYaw = self.yaw();
        out.prevPitch = self.pitch();
        out.tickYaw = self.tickYaw();
        out.tickPitch = self.tickPitch();
    }

    /** {@link PlayerContext#clickExcess}. */
    double clickExcess(TrackedPlayer decoy) {
        pose();
        return geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                self.sneaking(), self.eyeHeightUncertain(), decoy)
                - (gameMode.possiblyAtPick(GameModeTracker.CREATIVE, owner.legacyClient())
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH);
    }

    /**
     * How far the target is beyond reach from the attacker's eye in any direction, judged when the attack arrives,
     * or NaN when that cannot be judged. Uses only state that is final at arrival (the eye of the previous tick and its
     * sneak state, whose C0B came before that tick's flying packet; both heights while it may have changed; the
     * client's view of the target before this tick) and the most lenient game mode, so a positive
     * value is impossible for a legitimate client. This is what lets an impossible hit be cancelled before the
     * server processes it.
     */
    double pointExcessNow(int entityId) {
        TrackedPlayer target = entities.get(entityId);
        long acked = latency.ackedSequence();
        boolean legacy = owner.legacyClient();
        double limit = reach(legacy, -1L);
        double extra = spearExtra(limit, -1L);
        limit += extra > 0.0D ? extra + AttackGeometry.SPEAR_MARGIN : 0.0D;
        if (target == null) {
            MobHulls.Hull hull = owner.mobHulls().get(entityId);
            if (hull == null || !hull.spawnedOnClient(acked) || !self.hasPosition() || owner.pendingTeleports() > 0
                    || owner.teleportedAfterPick(owner.teleportAnswers()) || owner.anyRiding(entityId)
                    || gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
                return Double.NaN;
            }
            pose();
            return hullDistance(hull) - limit;
        }
        if (target == null || !target.spawnedOnClient(acked) || !self.hasPosition() || owner.pendingTeleports() > 0
                || owner.teleportedAfterPick(owner.teleportAnswers())
                || gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return Double.NaN;
        }
        pose();
        if (owner.anyRiding(entityId)) {
            return ridingReach.distance(entityId, target) - limit;
        }
        if (target.degraded()) {
            return geometry.hullPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                    self.sneaking(), self.eyeHeightUncertain(), target) - limit;
        }
        return geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                self.sneaking(), self.eyeHeightUncertain(), target) - limit;
    }

    /**
     * True if the mouse-over of the tick this flying packet ends ({@code curYaw}/{@code curPitch} its rotation) certainly
     * held player {@code entityId}: every legitimate look enters its box within 3.0 ({@link AttackGeometry#certainlyPicked}).
     * False whenever that is not sure (no exact eye, a teleport, riding, spectator or another camera, a degraded or
     * unspawned target). Call before the flying packet moves the attacker or the entities. {@code oneTick}: as
     * {@link #resolve}; without it the eye of a client that skips idle ticks is not exact.
     */
    boolean certainlyPicked(int entityId, float curYaw, float curPitch, boolean oneTick) {
        span(oneTick);
        try {
            return certainlyPicked(entityId, curYaw, curPitch);
        } finally {
            geometry.setSpan(false);
        }
    }

    private boolean certainlyPicked(int entityId, float curYaw, float curPitch) {
        TrackedPlayer target = entities.get(entityId);
        boolean legacy = owner.legacyClient();
        if (target == null || target.degraded() || !target.spawnedOnClient(latency.ackedSequence())
                || !self.hasPosition() || !self.hasLook() || !geometry.exact(self.positionExact())
                || owner.pendingTeleports() > 0
                || owner.teleportedAfterPick(owner.teleportAnswers()) || owner.anyRiding(entityId)
                || owner.cameraAwayThisTick() || gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return false;
        }
        pose();
        return geometry.certainlyPicked(self.baseX(), self.baseY(), self.baseZ(), self.sneaking(),
                self.eyeHeightUncertain(), self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(),
                self.tickPitch(), target, AttackResult.SURVIVAL_REACH);
    }

    /**
     * The most the eye can be from {@code target}'s box where both stand now ({@link AttackGeometry#maxPointDistance}),
     * whatever the look. Not for a degraded target.
     */
    double maxPointDistance(TrackedPlayer target) {
        pose();
        return geometry.maxPointDistance(self.x(), self.y(), self.z(), self.sneaking(), self.eyeHeightUncertain(), target);
    }

    /**
     * How far a right click on {@code entityId} lies beyond the entity reach, judged when it arrives, or NaN when that
     * cannot be judged (the same cases as {@link #pointExcessNow}; players and tracked mobs). An INTERACT_AT is judged
     * on its hit point, an INTERACT on the nearest point of the box grown by the collision border.
     */
    double interactExcessNow(int entityId, boolean at, float x, float y, float z) {
        TrackedPlayer target = entities.get(entityId);
        if (target == null) {
            target = mobs.get(entityId);
        }
        long acked = latency.ackedSequence();
        boolean legacy = owner.legacyClient();
        if (target == null || !target.spawnedOnClient(acked) || !self.hasPosition() || owner.pendingTeleports() > 0
                || owner.teleportedAfterPick(owner.teleportAnswers()) || target.degraded()
                || owner.anyRiding(entityId) || gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return Double.NaN;
        }
        double limit = reach(legacy, -1L);
        pose();
        // A 1.21.11+ item pick's hit point may lie beyond the reach (its ray grows with the client's motion); the click
        // is sent only while the box is within it, so that is judged.
        double distance = at && !geometry.itemPick()
                ? geometry.minHitPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                self.sneaking(), self.eyeHeightUncertain(), target, x, y, z)
                : geometry.interactPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                self.sneaking(), self.eyeHeightUncertain(), target);
        return distance - limit;
    }

    /**
     * ReachB's bound on a mob kept as a box ({@link MobHulls}): from the attacker's eye (its sneak state's heights, the
     * omission slack) to the box of every hitbox the client can show it with, grown by the border.
     */
    private double hullDistance(MobHulls.Hull hull) {
        hull.positionBox(hullScratch);
        geometry.eyeRange(self.sneaking(), self.eyeHeightUncertain(), eyeScratch);
        int protocol = owner.protocol();
        double w = MobSizes.halfWidth(hull.type, protocol);
        eyeBoxScratch[0] = self.baseX();
        eyeBoxScratch[1] = self.baseY() + eyeScratch[0];
        eyeBoxScratch[2] = self.baseZ();
        eyeBoxScratch[3] = self.baseX();
        eyeBoxScratch[4] = self.baseY() + eyeScratch[1];
        eyeBoxScratch[5] = self.baseZ();
        return geometry.boxPointDistance(eyeBoxScratch, geometry.omissionSlack(self.positionExact()),
                hullScratch[0] - w, hullScratch[1], hullScratch[2] - w, hullScratch[3] + w,
                hullScratch[4] + MobSizes.height(hull.type, protocol), hullScratch[5] + w);
    }

    /** Where a dismount puts a rider of {@code vehicleId} ({@link RidingReach#dismountBox}); false if not tracked. */
    boolean dismountBox(int vehicleId, double[] out) {
        return ridingReach.dismountBox(vehicleId, out);
    }

    long attackSerial() {
        return attackSerial;
    }

    long attacksSettledThrough() {
        return attacksSettledThrough;
    }

    long droppedAttacks() {
        return droppedAttacks;
    }

    /** Attacks judged by {@link #judgeUnaimed}. */
    long unaimedAttacks() {
        return unaimedAttacks;
    }
}
