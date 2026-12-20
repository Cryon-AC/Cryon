package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * Attacks of one {@link PlayerContext} waiting for the flying packet that ends their tick, with their packet order
 * facts and fresh view, and their resolution into {@link AttackResult}s for the {@link AttackListener}s.
 */
final class AttackQueue {

    /** Attacks one client tick may hold; more are dropped ({@link #droppedAttacks()}). */
    static final int MAX_PENDING_ATTACKS = 16;
    /** Right clicks with a hit point on a player one client tick may hold; more are not judged. */
    static final int MAX_PENDING_HIT_POINTS = 4;
    /** Points of a fresh view; a view that needs more is not judged. */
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
    private final AttackResult attackResult = new AttackResult();
    private final CalmJitter calmJitter = new CalmJitter();

    // Attacks waiting for the end of their tick, with their packet order facts.
    private final int[] pendingTargets = new int[MAX_PENDING_ATTACKS];
    private final long[] pendingNanos = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingSwung = new boolean[MAX_PENDING_ATTACKS];
    private final boolean[] pendingAfterAction = new boolean[MAX_PENDING_ATTACKS];
    private final long[] pendingAcked = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingAnswers = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingSerials = new long[MAX_PENDING_ATTACKS];
    // Fresh view per pending attack (see AttackResult.freshRayDistance): x, y, z, radius per point.
    private final long[] pendingHeld = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingStalled = new boolean[MAX_PENDING_ATTACKS];
    private final long[] pendingFloor = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingWindow = new long[MAX_PENDING_ATTACKS];
    private final int[] pendingFreshCount = new int[MAX_PENDING_ATTACKS];
    private final double[] pendingFresh = new double[MAX_PENDING_ATTACKS * MAX_FRESH_POINTS * 4];
    private int pendingCount;
    // Right clicks on players with a hit point (INTERACT_AT) waiting for the end of their tick.
    private final HitPointResult hitPointResult = new HitPointResult();
    private final int[] hitTargets = new int[MAX_PENDING_HIT_POINTS];
    private final long[] hitNanos = new long[MAX_PENDING_HIT_POINTS];
    private final float[] hitPoints = new float[MAX_PENDING_HIT_POINTS * 3];
    private int hitCount;
    private long droppedAttacks;
    /** Attacks seen so far. */
    private long attackSerial;
    /** {@link #attackSerial} when the pending attacks were last resolved or discarded. */
    private long attacksSettledThrough;

    AttackQueue(PlayerContext owner, LatencyTracker latency, SelfState self, EntityTracker entities,
                EntityTracker mobs, GameModeTracker gameMode, ContextListeners listeners) {
        this.owner = owner;
        this.latency = latency;
        this.self = self;
        this.entities = entities;
        this.mobs = mobs;
        this.gameMode = gameMode;
        this.listeners = listeners;
    }

    /** A {@code C02} attack arrived: numbers it. */
    void onArrival(long nanos) {
        attackSerial++;
        calmJitter.onAttack(nanos);
    }

    /** An own transaction was answered with this round trip. */
    void onAnswer(long rttNanos, long nanos) {
        calmJitter.onAnswer(rttNanos, nanos);
    }

    /** Queues the attack that just arrived ({@link #onArrival}) until the flying packet that ends its tick. */
    void enqueue(long nanos, int entityId, boolean swung, boolean afterEntityAction, long teleportAnswers) {
        if (pendingCount == MAX_PENDING_ATTACKS) {
            droppedAttacks++;
            return;
        }
        pendingTargets[pendingCount] = entityId;
        pendingNanos[pendingCount] = nanos;
        pendingSwung[pendingCount] = swung;
        pendingAfterAction[pendingCount] = afterEntityAction;
        pendingAcked[pendingCount] = latency.ackedSequence();
        pendingAnswers[pendingCount] = teleportAnswers;
        pendingSerials[pendingCount] = attackSerial;
        pendingStalled[pendingCount] = owner.answersStalled(nanos);
        freshView(nanos, entityId, pendingCount);
        pendingCount++;
    }

    /**
     * Queues a right click on a player with its hit point ({@code C02 INTERACT_AT}) until the flying packet that ends
     * its tick, when the rotation it was aimed with is known. Clicks on anything but a tracked player are ignored.
     */
    void enqueueHitPoint(long nanos, int entityId, float x, float y, float z) {
        if (hitCount == MAX_PENDING_HIT_POINTS || entities.get(entityId) == null) {
            return;
        }
        hitTargets[hitCount] = entityId;
        hitNanos[hitCount] = nanos;
        hitPoints[hitCount * 3] = x;
        hitPoints[hitCount * 3 + 1] = y;
        hitPoints[hitCount * 3 + 2] = z;
        hitCount++;
    }

    /** Drops the pending attacks unresolved (a respawn). */
    void discard() {
        hitCount = 0;
        pendingCount = 0;
        attacksSettledThrough = attackSerial;
    }

    /**
     * Records how far the client's view was held back when attack {@code slot} arrived, and where a client with the
     * connection's floor round trip would have shown the target (see {@link AttackResult#freshRayDistance}).
     */
    private void freshView(long nanos, int entityId, int slot) {
        pendingFreshCount[slot] = 0;
        pendingWindow[slot] = -1;
        long floor = latency.floorNanos(nanos);
        pendingFloor[slot] = floor;
        if (floor < 0) {
            pendingHeld[slot] = -1;
            return;
        }
        pendingHeld[slot] = Math.max(0L, latency.oldestPendingAgeNanos(nanos) - floor - TICK_NANOS);
        TrackedPlayer target = entities.get(entityId);
        if (target == null || target.degraded()) {
            return;
        }
        long calm = calmJitter.allowanceNanos(nanos, floor);
        boolean slowLine = floor > PlayerContext.highFloorNanos;
        if (slowLine && calm < 0) {
            return;
        }
        long window = Math.max(PlayerContext.freshToleranceNanos, calm < 0
                ? PlayerContext.unknownWindowNanos : Math.min(PlayerContext.maxCalmAllowanceNanos, calm));
        if (slowLine) {
            window = Math.max(window, (long) (floor * PlayerContext.highFloorWindowPerFloor));
        }
        long cutoff = nanos - floor - window;
        long acked = latency.ackedSequence();
        long freshSeq = latency.sequenceSentBy(cutoff);
        if (freshSeq <= acked) {
            return;
        }
        long oldSeq = latency.sequenceSentBy(cutoff - PlayerContext.interpolationNanos);
        int n = target.freshView(freshSeq, oldSeq, oldSeq <= acked, pendingFresh,
                slot * MAX_FRESH_POINTS * 4, MAX_FRESH_POINTS);
        pendingFreshCount[slot] = n;
        pendingWindow[slot] = window;
    }

    /** Resolves every pending attack with the rotation of the flying packet that ended their tick. */
    void resolve(float curYaw, float curPitch) {
        boolean legacy = owner.legacyClient();
        // The last target evaluated in this tick and its status: the attacker, the rotations and the target's branches
        // do not change within the loop, and listeners change no field but the status, so a repeat keeps r's geometry.
        TrackedPlayer evaluated = null;
        AttackResult.Status evaluatedStatus = null;
        for (int i = 0; i < pendingCount; i++) {
            AttackResult r = attackResult;
            // 1.8.9 getMouseOver: 6.0 in creative (PlayerControllerMP.extendedReach), otherwise 3.0.
            double reachLimit = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, legacy)
                    ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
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
            if (target == null) {
                r.status = AttackResult.Status.UNKNOWN_TARGET;
            } else if (!target.spawnedOnClient(latency.ackedSequence())) {
                r.status = AttackResult.Status.NOT_ON_CLIENT;
            } else if (!self.hasPosition() || !self.hasLook() || owner.pendingTeleports() > 0
                    || owner.teleportedAfterPick(pendingAnswers[i])) {
                r.status = AttackResult.Status.NO_ATTACKER_STATE;
            } else if (target.degraded()) {
                r.status = AttackResult.Status.DEGRADED;
            } else if (owner.anyRiding(pendingTargets[i])) {
                r.status = AttackResult.Status.VEHICLE;
            } else if (owner.cameraAwayThisTick()) {
                r.status = AttackResult.Status.CAMERA;
            } else if (target == evaluated) {
                r.status = evaluatedStatus;
            } else {
                geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                        self.sneaking(), self.eyeHeightUncertain(),
                        self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(), target, reachLimit, r);
                evaluated = target;
                evaluatedStatus = r.status;
                r.targetId = pendingTargets[i];
                r.serial = pendingSerials[i];
                r.arrivalNanos = pendingNanos[i];
                r.clientTick = self.tick();
            }
            r.reachLimit = reachLimit;
            r.spectatorPossible = gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy);
            r.swung = pendingSwung[i];
            r.afterEntityAction = pendingAfterAction[i];
            r.ackedSequenceAtArrival = pendingAcked[i];
            r.teleportAnswersAtArrival = pendingAnswers[i];
            r.heldNanos = pendingHeld[i];
            r.answersStalled = pendingStalled[i];
            r.floorNanos = pendingFloor[i];
            r.windowNanos = pendingWindow[i];
            r.freshRayDistance = Double.NaN;
            r.freshPointDistance = Double.NaN;
            int fresh = pendingFreshCount[i];
            if (fresh > 0 && r.status == AttackResult.Status.OK) {
                int offset = i * MAX_FRESH_POINTS * 4;
                r.freshRayDistance = geometry.rayDistanceToPoints(self.x(), self.y(), self.z(), self.positionExact(),
                        self.sneaking(), self.eyeHeightUncertain(),
                        self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(),
                        pendingFresh, offset, fresh);
                r.freshPointDistance = geometry.pointDistanceToPoints(self.x(), self.y(), self.z(),
                        self.positionExact(), pendingFresh, offset, fresh);
            }
            java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.atomic.LongAdder[]> perf =
                    Perf.detail();
            // A mob's attack is UNKNOWN_TARGET (as before mobs were tracked) to every listener that does not judge mobs.
            boolean mobAttack = r.mob;
            AttackResult.Status mobStatus = r.status;
            if (perf == null) {
                for (AttackListener listener : listeners.attack) {
                    if (mobAttack) {
                        r.status = listener.acceptsMobs() ? mobStatus : AttackResult.Status.UNKNOWN_TARGET;
                    }
                    listener.onAttack(owner, r);
                }
            } else {
                for (AttackListener listener : listeners.attack) {
                    if (mobAttack) {
                        r.status = listener.acceptsMobs() ? mobStatus : AttackResult.Status.UNKNOWN_TARGET;
                    }
                    long t0 = System.nanoTime();
                    listener.onAttack(owner, r);
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - t0);
                }
            }
        }
        pendingCount = 0;
        attacksSettledThrough = attackSerial;
        if (hitCount > 0) {
            resolveHitPoints(curYaw, curPitch);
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
                r.attackerPositionApproximate = !self.positionExact();
                r.targetCandidates = target.branchCount();
                r.outsideBox = AttackGeometry.hitPointOutsidePlayerBox(x, y, z);
                r.rayResidual = geometry.hitPointRayResidual(self.baseX(), self.baseY(), self.baseZ(),
                        self.positionExact(), self.sneaking(), self.eyeHeightUncertain(), self.yaw(), self.pitch(),
                        curYaw, curPitch, self.tickYaw(), self.tickPitch(), target, x, y, z);
            }
            for (PlayerContext.InteractListener listener : listeners.interact) {
                listener.onHitPoint(owner, r);
            }
        }
        hitCount = 0;
    }

    /**
     * How far the target is beyond reach from the attacker's eye in any direction, judged when the attack arrives,
     * or NaN when that cannot be judged. Uses only state that is final at arrival (the eye of the previous tick, the
     * client's view of the target before this tick), both eye heights and the most lenient game mode, so a positive
     * value is impossible for a legitimate client. This is what lets an impossible hit be cancelled before the
     * server processes it.
     */
    double pointExcessNow(int entityId) {
        TrackedPlayer target = entities.get(entityId);
        long acked = latency.ackedSequence();
        boolean legacy = owner.legacyClient();
        if (target == null || !target.spawnedOnClient(acked) || !self.hasPosition() || owner.pendingTeleports() > 0
                || owner.teleportedAfterPick(owner.teleportAnswers()) || target.degraded()
                || owner.anyRiding(entityId) || gameMode.possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return Double.NaN;
        }
        double limit = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, legacy)
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
        return geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), target)
                - limit;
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
        double limit = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, legacy)
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
        double distance = at
                ? geometry.minHitPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), target,
                x, y, z)
                : geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), target);
        return distance - limit;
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
}
