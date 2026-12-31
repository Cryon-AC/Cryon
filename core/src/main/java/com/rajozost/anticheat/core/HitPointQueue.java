package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult.Status;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.combat.HitPoints;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;

/**
 * Right clicks on players with their hit point ({@code C02 INTERACT_AT}) waiting for the flying packet that ends their
 * tick, when the rotation they were aimed with is known.
 */
final class HitPointQueue {

    /** Right clicks one client tick may hold; more are not judged. */
    static final int MAX = 4;

    private final PlayerContext owner;
    private final Attacker attacker;
    private final ReturnedEyes returned;
    private final EntityTracker entities;
    private final GameModeTracker gameMode;
    private final ContextListeners listeners;
    private final HitPointResult[] waiting = new HitPointResult[MAX];
    private int count;

    HitPointQueue(PlayerContext owner, Attacker attacker, ReturnedEyes returned, EntityTracker entities,
                  GameModeTracker gameMode, ContextListeners listeners) {
        this.owner = owner;
        this.attacker = attacker;
        this.returned = returned;
        this.entities = entities;
        this.gameMode = gameMode;
        this.listeners = listeners;
    }

    boolean isEmpty() {
        return count == 0;
    }

    /**
     * Clicks on anything but a tracked player are ignored. {@code arrivalExcess}: ReachC's distance beyond reach at
     * arrival ({@link PickBounds#interactExcess}), judged with the hit point. Returns whether it was queued.
     */
    boolean add(int entityId, float x, float y, float z, double arrivalExcess, long nanos) {
        if (count == MAX || entities.get(entityId) == null) {
            return false;
        }
        HitPointResult r = waiting[count];
        if (r == null) {
            waiting[count] = r = new HitPointResult();
        }
        count++;
        r.reset();
        r.targetId = entityId;
        r.hitX = x;
        r.hitY = y;
        r.hitZ = z;
        r.rounding = owner.translation().hitPointRounding(x, y, z);
        r.arrivalReachExcess = arrivalExcess;
        r.nanos = nanos;
        r.acked = owner.latency().ackedSequence();
        return true;
    }

    /**
     * Judges them against the client's view of the target before this tick (entities move after it) and the rotations of
     * the tick, as an attack ({@link AttackQueue#resolve}, which has set the pose and the span). {@code tickAcked}: the
     * last transaction answered before the tick.
     */
    void resolve(long tickAcked) {
        int n = count;
        if (n == 0) {
            return;
        }
        count = 0;
        boolean spear = attacker.takeSpear();
        for (int i = 0; i < n; i++) {
            HitPointResult r = waiting[i];
            TrackedPlayer target = entities.get(r.targetId);
            r.spectatorPossible = gameMode.possibly(GameModeTracker.SPECTATOR);
            r.spear = spear;
            r.status = status(target, r.targetId);
            if (r.status == Status.OK) {
                judge(r, target, tickAcked);
            }
            listeners.onHitPoint(r);
        }
    }

    private Status status(TrackedPlayer target, int id) {
        return target == null ? Status.UNKNOWN_TARGET
                : !target.spawnedOnClient(owner.latency().ackedSequence()) ? Status.NOT_ON_CLIENT
                : !attacker.placed() || owner.pendingTeleports() > 0 ? Status.NO_ATTACKER_STATE
                : target.degraded() ? Status.DEGRADED
                : owner.anyRiding(id) ? Status.VEHICLE
                : owner.camera().cameraAwayThisTick() ? Status.CAMERA : Status.OK;
    }

    private void judge(HitPointResult r, TrackedPlayer target, long tickAcked) {
        AttackGeometry geometry = attacker.geometry;
        r.attackerPositionApproximate = attacker.against(target) > 0.0D
                || !geometry.eyeSlack().exact(owner.self().positionExact());
        r.border = geometry.border();
        r.halfWidth = target.halfWidth();
        r.height = target.height();
        // No check asks the blocks about a click: a client without room for its box may have picked in any pose. The point
        // lies on the ray of one eye only, so the others hide nothing.
        geometry.eyes().lowEyes(SwimPose.LYING);
        r.outsideBox = HitPoints.outside(r.hitX, r.hitY, r.hitZ, r.rounding, r.border, r.halfWidth, r.height);
        if (r.outsideBox > 0.0D) {
            r.movedBox = geometry.hitPoints().movedBox(attacker.eye(), target, r.hitX, r.hitY, r.hitZ, r.rounding);
        }
        // An item's pick is told from the one box the client had.
        r.rayResidual = target.mobType() >= 0 && target.sizeChanging() && geometry.itemPick() ? 0.0D
                : geometry.hitPoints().offRays(attacker.look(attacker.eye()), target, r.hitX, r.hitY, r.hitZ,
                        r.rounding);
        if (owner.clientBlocks() != null) {
            returned.judge(r, target, tickAcked, owner.clientBlocks());
        }
        geometry.eyes().lowEyes(SwimPose.OWN);
    }
}
