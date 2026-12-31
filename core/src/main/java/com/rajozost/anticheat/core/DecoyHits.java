package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * The client's hits on a player only it is shown ({@link PlayerContext#decoys}): what it may have picked with when the
 * hit arrives, and again with the look of its tick ({@link AttackQueue#resolve}). A tick's hits share one eye and look.
 */
final class DecoyHits {

    private final PlayerContext owner;
    private final Attacker attacker;
    private final AttackGeometry geometry;
    private final PickBounds bounds;
    private final ContextListeners listeners;
    private final AttackResult pick = new AttackResult();
    /** The first hit of the tick: its sneak state and teleport answers. */
    private final PendingAttack hit = new PendingAttack();
    private boolean waiting;
    private boolean known;

    DecoyHits(PlayerContext owner, Attacker attacker, PickBounds bounds, ContextListeners listeners) {
        this.owner = owner;
        this.attacker = attacker;
        this.geometry = attacker.geometry;
        this.bounds = bounds;
        this.listeners = listeners;
    }

    boolean waiting() {
        return waiting;
    }

    /** An attack on {@code decoyId} arrived. Anything that is no decoy is ignored. */
    void onHit(int decoyId, long nanos) {
        TrackedPlayer decoy = owner.decoys().get(decoyId);
        if (decoy == null) {
            return;
        }
        if (!waiting) {
            if (owner.skipsTicks()) {
                owner.spans().coverSkippedTicksUntil(nanos);
            } else if (owner.spans().hiddenTicks() > 0) {
                owner.spans().coverHiddenTicks(owner.spans().hiddenTicks());
            }
            waiting = true;
            hit.target = decoyId;
            hit.nanos = nanos;
            hit.sneaking = owner.self().sneaking();
            hit.teleportAnswers = owner.teleportAnswers();
            known = bounds.eyeKnown() && !owner.anyRiding(decoyId);
        }
        double excess = Double.NaN;
        if (known) {
            attacker.pose();
            facts();
            excess = decoy.degraded() ? Double.NaN
                    : geometry.minPointDistance(attacker.eye(hit), decoy) - pick.reachLimit;
        }
        listeners.onDecoyHit(decoyId, known ? pick : null, excess, nanos);
    }

    /** The tick ended; {@link AttackQueue#resolve} has set the look, the pose and the span. */
    void resolve() {
        if (!waiting) {
            return;
        }
        waiting = false;
        boolean sure = known && bounds.eyeKnown() && attacker.placed() && !owner.anyRiding(hit.target)
                && !owner.teleportedAfterPick(hit.teleportAnswers) && !owner.camera().cameraAwayThisTick();
        if (sure) {
            facts();
        }
        listeners.onDecoyLook(hit.target, sure ? pick : null, hit.nanos);
    }

    private void facts() {
        pick.reset();
        attacker.against(null);
        pick.reachLimit = attacker.reach(-1L);
        geometry.eyeFacts(attacker.look(attacker.eye(hit)), pick);
    }
}
