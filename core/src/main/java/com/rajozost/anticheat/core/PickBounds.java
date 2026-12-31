package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.ItemPick;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.PickView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;

/**
 * What is certain about a pick before the flying packet that ends its tick: how far beyond reach an attack or a right
 * click is in any direction, judged when it arrives, and whether the crosshair certainly held a player. Uses only state
 * that is final then (the eye of the previous tick and its sneak state, whose C0B came before that tick's flying packet;
 * both heights while it may have changed; the client's view of the target before this tick) and the most lenient game
 * mode, so a positive excess is impossible for a legitimate client and the hit can be cancelled before the server
 * processes it.
 */
final class PickBounds {

    private final PlayerContext owner;
    private final Attacker attacker;
    private final AttackGeometry geometry;
    private final SelfState self;
    private final EntityTracker entities;
    private final EntityTracker mobs;
    private final RidingReach riding;

    PickBounds(PlayerContext owner, Attacker attacker, SelfState self, EntityTracker entities, EntityTracker mobs,
               RidingReach riding) {
        this.owner = owner;
        this.attacker = attacker;
        this.geometry = attacker.geometry;
        this.self = self;
        this.entities = entities;
        this.mobs = mobs;
        this.riding = riding;
    }

    /** Whether the client's eye is known now, and that it picks what it hits. */
    boolean eyeKnown() {
        return self.hasPosition() && owner.pendingTeleports() == 0
                && !owner.teleportedAfterPick(owner.teleportAnswers()) && !attacker.mayBe(GameModeTracker.SPECTATOR, -1L);
    }

    /** How far an attack's target is beyond reach from the eye in any direction, or NaN when that cannot be judged. */
    double attackExcess(int entityId) {
        long acked = owner.latency().ackedSequence();
        TrackedPlayer target = entities.get(entityId);
        MobHulls.Hull hull = target == null ? owner.mobHulls().get(entityId) : null;
        boolean shown = target != null ? target.spawnedOnClient(acked) : hull != null && hull.spawnedOnClient(acked);
        if (!shown || !eyeKnown()) {
            return Double.NaN;
        }
        double limit = attacker.reach(-1L);
        double extra = attacker.spearExtra(limit, -1L);
        limit += extra > 0.0D ? extra + ItemPick.SPEAR_MARGIN : 0.0D;
        attacker.pose();
        attacker.against(target);
        boolean rides = owner.anyRiding(entityId);
        if (hull != null) {
            return rides ? Double.NaN : attacker.hullDistance(hull) - limit;
        }
        double distance = rides ? riding.distance(entityId, target)
                : target.degraded() ? geometry.hullPointDistance(attacker.eye(), target)
                : geometry.minPointDistance(attacker.eye(), target);
        return distance - limit;
    }

    /**
     * How far a right click on a player or tracked mob lies beyond the entity reach, or NaN when that cannot be judged.
     * An INTERACT_AT is judged on its hit point, an INTERACT on the nearest point of the box grown by the collision
     * border.
     */
    double interactExcess(int entityId, boolean at, float x, float y, float z) {
        TrackedPlayer target = entities.get(entityId);
        if (target == null) {
            target = mobs.get(entityId);
        }
        if (target == null || !target.spawnedOnClient(owner.latency().ackedSequence()) || !eyeKnown()
                || target.degraded() || owner.anyRiding(entityId)) {
            return Double.NaN;
        }
        attacker.pose();
        attacker.against(target);
        attacker.takeSpear();
        geometry.eyes().lowEyes(SwimPose.LYING); // in any pose, as HitPointQueue.judge
        // A 1.21.11+ item pick's hit point may lie beyond the reach (its ray grows with the client's motion); the click
        // is sent only while the box is within it, so that is judged.
        double distance = at && !geometry.itemPick()
                ? geometry.hitPoints().distance(attacker.eye(), target, x, y, z,
                        owner.translation().hitPointRounding(x, y, z))
                : geometry.interactPointDistance(attacker.eye(), target);
        geometry.eyes().lowEyes(SwimPose.OWN);
        geometry.setSpear(0.0D);
        return distance - attacker.reach(-1L);
    }

    /**
     * True if the mouse-over of the tick this flying packet ends ({@code yaw}/{@code pitch} its rotation) certainly held
     * player {@code entityId}: every legitimate look enters its box within 3.0 ({@link AttackGeometry#certainlyPicked}).
     * False whenever that is not sure (no exact eye, a teleport, riding, spectator or another camera, a degraded target,
     * one that is not spawned yet or may be removed already, or one the eye may stand in). Call before the flying packet moves the attacker or the
     * entities. {@code oneTick}: as {@link AttackQueue#resolve}; without it the eye of a client that skips idle ticks is
     * not exact.
     */
    boolean certainlyPicked(int entityId, float yaw, float pitch, boolean oneTick) {
        TrackedPlayer target = entities.get(entityId);
        if (target == null || target.degraded() || target.destroyWritten()
                || !target.spawnedOnClient(owner.latency().ackedSequence())
                || !eyeKnown() || !self.hasLook() || owner.anyRiding(entityId) || owner.camera().cameraAwayThisTick()) {
            return false;
        }
        attacker.startSpan(yaw, pitch, oneTick);
        attacker.pose();
        boolean picked = geometry.eyeSlack().exact(self.positionExact()) && attacker.against(target) == 0.0D;
        if (picked) {
            PickView view = attacker.look(attacker.eye());
            picked = geometry.minPointDistance(view, target) > 0.0D
                    && geometry.certainlyPicked(view, target, AttackResult.SURVIVAL_REACH);
        }
        attacker.endSpan();
        return picked;
    }

    /**
     * The most the eye can be from {@code target}'s box where both stand now ({@link AttackGeometry#maxPointDistance}),
     * whatever the look. Not for a degraded target.
     */
    double maxPointDistance(TrackedPlayer target) {
        attacker.pose();
        return geometry.maxPointDistance(attacker.eye().at(self.x(), self.y(), self.z(), true), target);
    }
}
