package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.AttackResult.Status;
import com.rajozost.anticheat.core.combat.PickView;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.Fireball;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;

/**
 * Attacks of one {@link PlayerContext} waiting for the flying packet that ends their tick, and their resolution into
 * {@link AttackResult}s for the {@link AttackListener}s.
 */
final class AttackQueue {

    /** Attacks one client tick may hold; more are dropped ({@link #droppedAttacks()}) and the platform cancels them. */
    static final int MAX_PENDING_ATTACKS = 16;

    final Attacker attacker;
    /** How far the client's answers are behind, at each attack and tick. */
    final HeldAnswers held;
    /** What is certain about a pick before its tick ends. */
    final PickBounds bounds;
    /** Right clicks on players with a hit point, resolved with the attacks. */
    final HitPointQueue hitPoints;
    /** Hits on players only this client is shown, resolved with the attacks. */
    final DecoyHits decoys;
    final RidingReach riding;
    /** Where a modern server's client may stand besides. */
    private final ReturnedEyes returned;

    private final PlayerContext owner;
    private final LatencyTracker latency;
    private final SelfState self;
    private final EntityTracker entities;
    private final EntityTracker mobs;
    private final ContextListeners listeners;
    private final AttackGeometry geometry;

    /** Made when first needed; the last one holds an attack judged on arrival. */
    private final PendingAttack[] pending = new PendingAttack[MAX_PENDING_ATTACKS + 1];
    private int count;
    private final AttackResult result = new AttackResult();
    /** The hit on what a client that answers within its window shows (BacktrackE). */
    private final AttackResult freshResult = new AttackResult();
    private final AttackResult idleResult = new AttackResult();
    /** The geometry of a hit on a fireball (AntiFireball), kept apart: other listeners see it as UNKNOWN_TARGET. */
    private final AttackResult fireballResult = new AttackResult();

    // The last target evaluated in this tick and what came of it: the attacker, the rotations and the target's branches
    // do not change within a tick, and listeners change no field but the status, so a repeat keeps the geometry.
    private TrackedPlayer evaluated;
    private Status evaluatedStatus;
    private boolean evaluatedSneaking;
    private boolean evaluatedSwimEye;
    /** The same for {@link #freshResult}. */
    private TrackedPlayer evaluatedFresh;
    private boolean evaluatedFreshSneaking;

    /** The end of the client's last tick: when, and what it had answered. */
    private long tickNanos;
    private long tickAcked;

    /** The attacks are resolved because the client answers the server now ({@link AttackResult#answeredSince}). */
    boolean answering;
    private long droppedAttacks;
    private long unaimedAttacks;
    private long attackSerial;
    private long attacksSettledThrough;

    AttackQueue(PlayerContext owner, LatencyTracker latency, SelfState self, EntityTracker entities,
                EntityTracker mobs, GameModeTracker gameMode, ContextListeners listeners) {
        this.owner = owner;
        this.latency = latency;
        this.self = self;
        this.entities = entities;
        this.mobs = mobs;
        this.listeners = listeners;
        attacker = new Attacker(owner, self, gameMode);
        geometry = attacker.geometry;
        held = new HeldAnswers(latency, owner.leg(), owner.socket());
        riding = new RidingReach(owner, self, entities, mobs, geometry);
        bounds = new PickBounds(owner, attacker, self, entities, mobs, riding);
        returned = new ReturnedEyes(attacker);
        hitPoints = new HitPointQueue(owner, attacker, self, entities, gameMode, listeners);
        decoys = new DecoyHits(owner, attacker, bounds, listeners);
    }

    /** A {@code C02} attack arrived: numbers and dates it. */
    void onArrival(long nanos) {
        attackSerial++;
        held.onArrival(nanos, !owner.skipsTicks());
    }

    /**
     * Queues the attack that just arrived ({@link #onArrival}) until the flying packet that ends its tick. One the full
     * queue cannot hold is dropped, unless the client skips idle ticks: a span until its next flying packet may be many
     * ticks, so it may hold more attacks than a tick does, and the rotation of the attack's tick is only known when that
     * packet comes. So it is judged now, on the nearest point in any direction ({@link Status#UNAIMED}, ReachB), against
     * the client's view with the ticks it may have skipped since its last flying packet (the caller covers them first,
     * {@code PlayerContext.coverSkippedTicks}): a cheat could otherwise send sixteen attacks and then an impossible one.
     * Returns whether it was queued. {@code charge}: {@link AttackResult#charge}.
     */
    boolean enqueue(long nanos, int entityId, boolean swung, boolean afterEntityAction, boolean afterMovement,
                    long teleportAnswers, byte charge) {
        boolean fits = !full();
        if (!fits && !owner.skipsTicks()) {
            droppedAttacks++;
            return false;
        }
        PendingAttack a = pending[count];
        if (a == null) {
            pending[count] = a = new PendingAttack();
        }
        a.target = entityId;
        a.nanos = nanos;
        a.serial = attackSerial;
        a.swung = swung;
        a.afterAction = afterEntityAction;
        a.afterMovement = afterMovement;
        a.charge = charge;
        a.acked = latency.ackedSequence();
        a.teleportAnswers = teleportAnswers;
        a.sneaking = self.sneaking();
        TrackedPlayer target = tracked(entityId);
        // Only an attack on something the client was sent makes a second a fighting one: an attack on an id the server
        // never spawned for it (the server ignores it) would keep every second "fighting" and the calm jitter unknown.
        if (target != null || owner.mobHulls().get(entityId) != null) {
            held.onFight(nanos);
        }
        if (!fits) {
            unaimedAttacks++;
            a.unknownView();
            attacker.pose();
            judge(a, false);
            geometry.setSpear(0.0D);
            return false;
        }
        a.stalled = owner.answersStalled(held.date(a, target));
        count++;
        return true;
    }

    private TrackedPlayer tracked(int entityId) {
        TrackedPlayer target = entities.get(entityId);
        return target != null ? target : mobs.get(entityId);
    }

    /** An attack or a right click's hit point waits for the look of its tick ({@link #resolve}). */
    boolean waiting() {
        return count > 0 || !hitPoints.isEmpty() || decoys.waiting();
    }

    /** True if the next attack would not fit the queue ({@link #MAX_PENDING_ATTACKS}). */
    boolean full() {
        return count == MAX_PENDING_ATTACKS;
    }

    /** The swing a 1.9+ client sends after an attack arrived: it belongs to the attack queued last. */
    void markSwung() {
        if (count > 0) {
            pending[count - 1].swung = true;
        }
    }

    /**
     * Resolves every pending attack and hit point with the rotation of the flying packet that ended their tick. {@code
     * oneTick}: the span since the previous flying packet was certainly one tick ({@link AttackGeometry#setSpan}).
     */
    void resolve(float yaw, float pitch, boolean oneTick) {
        if (waiting()) {
            attacker.startSpan(yaw, pitch, oneTick);
            attacker.pose();
            evaluated = null;
            evaluatedFresh = null;
            for (int i = 0; i < count; i++) {
                judge(pending[i], true);
            }
            count = 0;
        }
        attacker.noSpear();
        attacksSettledThrough = attackSerial;
        hitPoints.resolve();
        decoys.resolve();
        attacker.endSpan();
    }

    /**
     * What the attack that just arrived hits if its tick is an idle one, so aimed as the client last said, or null if
     * that is not all it takes to judge it. A hit is one that a client which stands still makes. A miss proves nothing:
     * the look of the attack's tick may still come, and the targets are where the client's last tick showed them.
     */
    AttackResult ifIdle() {
        PendingAttack a = count > 0 ? pending[count - 1] : null;
        if (a == null || a.serial != attackSerial || a.stalled || a.freshCount > 0) {
            return null;
        }
        AttackResult r = idleResult;
        TrackedPlayer target = tracked(a.target);
        Status status = status(a, target, owner.mobHulls().get(a.target), true);
        if (status == Status.OK) {
            aimIfIdle(a, target, r);
        } else if (status == Status.UNKNOWN_TARGET) {
            r.reset();
            r.status = status;
        } else {
            return null;
        }
        a.describe(r);
        r.freshRayDistance = Double.NaN;
        r.spectatorPossible = false;
        return r;
    }

    private void aimIfIdle(PendingAttack a, TrackedPlayer target, AttackResult r) {
        double reach = attacker.reach(-1L);
        attacker.startSpan(self.yaw(), self.pitch(), false);
        attacker.pose();
        geometry.setSpear(attacker.spearExtra(reach, a.freshSeq));
        geometry.evaluate(look(a), target, reach, r);
        r.reachLimit = reach;
        attacker.noSpear();
        attacker.endSpan();
    }

    /** A tick is over, and its attacks resolved. */
    void endTick(long nanos) {
        tickNanos = nanos;
        tickAcked = latency.ackedSequence();
    }

    /** {@code aimed}: with the look of its tick; else on arrival, in any direction. */
    private void judge(PendingAttack a, boolean aimed) {
        AttackResult r = result;
        // A longer reach that a client answering within the window would no longer have is a held view's (BacktrackE), as
        // a target's old position is: a line stalls too. One that holds more often than a line does keeps none.
        double freshReach = attacker.reach(a.freshSeq);
        double reach = held.heldOften() ? freshReach : attacker.reach(-1L);
        geometry.setSpear(attacker.spearExtra(reach, a.freshSeq));
        TrackedPlayer target = tracked(a.target);
        // A mob beyond the model's cap: only the box of its server positions is known (ReachB, like DEGRADED).
        MobHulls.Hull hull = target == null ? owner.mobHulls().get(a.target) : null;
        r.mob = hull != null || target != null && entities.get(a.target) == null;
        Status status = status(a, target, hull, aimed);
        if (status == Status.OK) {
            status = evaluate(a, target, reach, r);
        } else {
            evaluated = null;
            r.reset();
            if (status == Status.HELD && a.freshCount == 0) {
                // A client within the window shows what the branches show: the hit is judged on them.
                geometry.evaluate(look(a), target, reach, r);
            } else if (status == Status.UNKNOWN_TARGET && aimed) {
                judgeFireball(a, reach);
            } else {
                // No check asks the blocks about such a hit: on a modern server it may have had any pose.
                geometry.eyes().lowEyes(owner.modernSelf() == null ? SwimPose.OWN : SwimPose.LYING);
                r.minPointDistance = coarseDistance(status, a, target, hull);
                geometry.eyes().lowEyes(SwimPose.OWN);
            }
        }
        r.status = status;
        r.reachLimit = reach;
        r.freshReachLimit = freshReach;
        a.describe(r);
        r.clientTick = self.tick();
        r.spectatorPossible = attacker.mayBe(GameModeTracker.SPECTATOR, a.freshSeq);
        r.charge = AttackCharge.settle(a.charge, aimed ? owner.spans().tickGap() : owner.spans().tickGapAt(a.nanos));
        r.heldSerial = held.heldSerial();
        r.heldOften = held.heldOften();
        judgeFreshView(r, a, target);
        r.tickNanos = tickNanos;
        r.tickAcked = tickAcked;
        r.answeredSince = answering || latency.ackedSequence() != a.acked || owner.teleportAnswers() != a.teleportAnswers;
        if (owner.clientBlocks() != null) {
            returned.judge(r, a, target, owner.clientBlocks());
        }
        listeners.onAttack(r);
    }

    /** Whether the hit's geometry can be judged ({@link Status#OK}, or {@link Status#UNAIMED} on arrival), or why not. */
    private Status status(PendingAttack a, TrackedPlayer target, MobHulls.Hull hull, boolean aimed) {
        if (target == null && hull == null) {
            return Status.UNKNOWN_TARGET;
        }
        long acked = latency.ackedSequence();
        if (!(target != null ? target.spawnedOnClient(acked) : hull.spawnedOnClient(acked))) {
            // The client attacks it, so it shows it: if even a client answering within the window had answered the
            // spawn, this one holds its answers (review 2026-12-20: they kept every such hit unjudged).
            return target != null && a.freshSeq >= 0 && target.spawnedOnClient(a.freshSeq) && attacker.placed()
                    && !target.degraded() ? Status.HELD : Status.NOT_ON_CLIENT;
        }
        boolean teleporting = owner.pendingTeleports() > 0;
        if (!attacker.placed() || owner.teleportedAfterPick(a.teleportAnswers)
                || teleporting && (target == null || !aimed)) {
            return Status.NO_ATTACKER_STATE;
        }
        if (target == null || target.degraded()) {
            return Status.DEGRADED;
        }
        if (teleporting && a.freshSeq >= 0 && owner.oldestTeleportSeq() < a.freshSeq) {
            // A client answers an S08 the moment it handles it, before any later attack (TCP order): an attack while
            // one waits was aimed from where the client reported itself. One that waits longer than a client answering
            // within the window would let it is held back (its C06 with the transactions after it).
            return Status.HELD;
        }
        return owner.anyRiding(a.target) ? Status.VEHICLE
                : owner.camera().cameraAwayThisTick() ? Status.CAMERA
                : aimed ? Status.OK : Status.UNAIMED;
    }

    /**
     * The nearest point of every box the client can show, for a hit judged on no more (ReachB). NaN while that is not
     * known: a rider no vehicle bounds, or a target without a model while the eye may be on a vehicle or the camera
     * elsewhere (review 2026-12-20: degraded hits went unjudged).
     */
    private double coarseDistance(Status status, PendingAttack a, TrackedPlayer target, MobHulls.Hull hull) {
        switch (status) {
            case DEGRADED:
                return owner.anyRiding(a.target) || owner.camera().cameraAwayThisTick() ? Double.NaN
                        : hull != null ? attacker.hullDistance(hull)
                        : geometry.hullPointDistance(attacker.eye(a), target);
            case VEHICLE:
                return riding.distance(a.target, target);
            case UNAIMED:
                return geometry.minPointDistance(attacker.eye(a), target);
            default:
                return Double.NaN;
        }
    }

    /** The geometry of a hit on what the client shows, in {@code r}. */
    private Status evaluate(PendingAttack a, TrackedPlayer target, double reach, AttackResult r) {
        if (target != evaluated || a.sneaking != evaluatedSneaking || reach != r.reachLimit) {
            geometry.evaluate(look(a), target, reach, r);
            evaluated = target;
            evaluatedStatus = r.status;
            evaluatedSneaking = a.sneaking;
            evaluatedSwimEye = r.swimEye;
        }
        r.swimEye = evaluatedSwimEye;
        return evaluatedStatus;
    }

    private PickView look(PendingAttack a) {
        return attacker.look(attacker.eye(a));
    }

    /** The hit on what a client that answers within its window shows ({@link AttackResult#freshRayDistance}). */
    private void judgeFreshView(AttackResult r, PendingAttack a, TrackedPlayer target) {
        r.freshRayDistance = Double.NaN;
        r.freshPointDistance = Double.NaN;
        if (r.status == Status.HELD && a.freshCount == 0) {
            r.freshAsShown();
            return;
        }
        if (r.status != Status.OK && r.status != Status.HELD) {
            return;
        }
        measureFreshView(r, a, target);
        if (r.freshReachLimit < r.reachLimit && r.freshRayDistance != r.freshRayDistance) {
            r.freshAsShown();
        }
    }

    private void measureFreshView(AttackResult r, PendingAttack a, TrackedPlayer target) {
        boolean needed = a.freshCount > 0;
        // Whether TrackedPlayer.fresh is followed for this client's ticks and this target.
        if (r.status == Status.OK && !owner.skipsTicks() && !target.queued()) {
            TrackedPlayer within = target.fresh();
            if (within != null) {
                if (within != evaluatedFresh || a.sneaking != evaluatedFreshSneaking) {
                    geometry.evaluate(look(a), within, r.freshReachLimit, freshResult);
                    evaluatedFresh = within;
                    evaluatedFreshSneaking = a.sneaking;
                }
                r.setFresh(freshResult);
            }
            // If no line explains its holds, the hit is judged by when it arrived, not by when the uplink clock says it
            // was sent: a lag switch holds both ways and would be dated back every time.
            needed &= r.heldOften && !(r.freshRayDistance > r.freshReachLimit);
        }
        if (needed) {
            freshDistances(r, a, target);
        }
    }

    /**
     * The attack's distances to the points of its fresh view, from the eye evaluate() uses: without the swimming eye, and
     * with it only when the other eyes put the hit beyond reach there ({@link AttackResult#setFresh}).
     */
    private void freshDistances(AttackResult r, PendingAttack a, TrackedPlayer target) {
        attacker.upright();
        double ray = freshRay(a, target);
        double point = freshPoint(a, target);
        attacker.pose();
        if (!geometry.eyes().lowPossible() || !(ray > r.freshReachLimit)) {
            r.setFresh(ray, point, ray, point, ray, point);
            return;
        }
        // Without the swimming pose only the crouching eye of a client without room to stand comes in.
        attacker.upright();
        geometry.eyes().lowEyes(SwimPose.CROUCHED);
        double crouchedRay = freshRay(a, target);
        double crouchedPoint = freshPoint(a, target);
        attacker.pose();
        geometry.eyes().lowEyes(SwimPose.LYING);
        r.setFresh(ray, point, crouchedRay, crouchedPoint, freshRay(a, target), freshPoint(a, target));
        geometry.eyes().lowEyes(SwimPose.OWN);
    }

    private double freshRay(PendingAttack a, TrackedPlayer target) {
        return geometry.rayDistanceToPoints(look(a), a.fresh, a.freshCount, target.halfWidth(), target.height());
    }

    private double freshPoint(PendingAttack a, TrackedPlayer target) {
        return geometry.pointDistanceToPoints(attacker.eye(a), a.fresh, a.freshCount, target.halfWidth(),
                target.height());
    }

    /**
     * A hit on a fireball: one that cannot be picked at all (small fireball, wither skull) is recorded as such, a large
     * one judged like a hit on a player with the fireball's branches and pick border 1.0. Not judged while the eye or
     * the client's view is uncertain (no position or look yet, a teleport in flight, riding, another camera, idle
     * ticks that no window of flying packets bounds yet, answers held beyond the window), nor for a 1.7 client (its
     * fireball positions are not modelled).
     */
    private void judgeFireball(PendingAttack a, double reach) {
        Fireball fireball = owner.fireballs().get(a.target);
        if (fireball == null || !fireball.possiblySpawned(latency.ackedSequence())) {
            return;
        }
        if (!fireball.pickable()) {
            owner.fireballHits().fireballHit(fireball.type(), Double.NaN, Double.NaN, reach);
            return;
        }
        // A second hit in a span of several ticks: the client's own copy may have flown off since the first.
        boolean movedByHit = fireball.ownHit() && owner.skipsTicks();
        fireball.onOwnHit();
        if (movedByHit || !fireball.possiblyShown() || owner.legacyClient() || !attacker.placed()
                || owner.teleportedAfterPick(a.teleportAnswers) || owner.pendingTeleports() > 0
                || owner.anyRiding(a.target) || owner.camera().cameraAwayThisTick()
                || !owner.spans().skippedTicksBounded() || a.stalled || a.freshSeq > latency.ackedSequence()) {
            return;
        }
        AttackResult f = fireballResult;
        // On a modern server the player may lie or crouch for want of room, which no packet of its own says.
        geometry.eyes().lowEyes(owner.modernSelf() == null ? SwimPose.OWN : SwimPose.LYING);
        geometry.evaluate(look(a), fireball, Fireballs.PICK_BORDER, reach, f);
        geometry.eyes().lowEyes(SwimPose.OWN);
        owner.fireballHits().fireballHit(fireball.type(), f.reachExpansion, f.minRayDistance, reach);
    }

    /** Attacks seen so far. */
    long attackSerial() {
        return attackSerial;
    }

    /** {@link #attackSerial} when the pending attacks were last resolved. */
    long attacksSettledThrough() {
        return attacksSettledThrough;
    }

    long droppedAttacks() {
        return droppedAttacks;
    }

    /** Attacks of a client that skips idle ticks judged on arrival, beyond what its span holds. */
    long unaimedAttacks() {
        return unaimedAttacks;
    }
}
