package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.tracking.Bodies;
import com.rajozost.anticheat.core.tracking.Fireball;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.version.SwimPose;

/** Attacks on what no {@link com.rajozost.anticheat.core.tracking.EntityTracker} follows, for {@link AttackQueue}. */
final class OtherHits {

    private final PlayerContext owner;
    private final LatencyTracker latency;
    private final Attacker attacker;
    /** The geometry of a hit on a fireball (AntiFireball), kept apart: other listeners see it as UNKNOWN_TARGET. */
    private final AttackResult fireballResult = new AttackResult();

    OtherHits(PlayerContext owner, LatencyTracker latency, Attacker attacker) {
        this.owner = owner;
        this.latency = latency;
        this.attacker = attacker;
    }

    /**
     * On a modern server the mob the attack is on, as the box of every place the client may show it at ({@link
     * Bodies#mob}). Null for anything else, and while the eye or the client's view is uncertain.
     */
    PickTarget mob(PendingAttack a) {
        return owner.modernSelf() == null || !viewKnown(a) ? null
                : owner.bodies().mob(a.target, latency.ackedSequence(), latency.sentSequence());
    }

    /** No teleport in flight, nobody rides, and the client sees with its own eyes. */
    private boolean viewKnown(PendingAttack a) {
        return attacker.placed() && !owner.teleportedAfterPick(a.teleportAnswers) && owner.pendingTeleports() == 0
                && !owner.anyRiding(a.target) && !owner.camera().cameraAwayThisTick();
    }

    /**
     * A hit on a fireball: one that cannot be picked at all (small fireball, wither skull) is recorded as such, a large
     * one judged like a hit on a player with the fireball's branches and pick border 1.0. Not judged while the eye or
     * the client's view is uncertain (no position or look yet, a teleport in flight, riding, another camera, idle
     * ticks that no window of flying packets bounds yet, answers held beyond the window), nor for a 1.7 client (its
     * fireball positions are not modelled).
     */
    void fireball(PendingAttack a, double reach) {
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
        if (movedByHit || !fireball.possiblyShown() || owner.legacyClient() || !viewKnown(a)
                || !owner.spans().skippedTicksBounded() || a.stalled || a.freshSeq > latency.ackedSequence()) {
            return;
        }
        AttackResult f = fireballResult;
        // On a modern server the player may lie or crouch for want of room, which no packet of its own says.
        attacker.geometry.eyes().lowEyes(owner.modernSelf() == null ? SwimPose.OWN : SwimPose.LYING);
        attacker.geometry.evaluate(attacker.look(attacker.eye(a)), fireball, Fireballs.PICK_BORDER, reach, f);
        attacker.geometry.eyes().lowEyes(SwimPose.OWN);
        owner.fireballHits().fireballHit(fireball.type(), f.reachExpansion, f.minRayDistance, reach);
    }
}
