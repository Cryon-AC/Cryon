package com.rajozost.anticheat.core.combat;

/**
 * Geometry of one right click on a player ({@code C02 INTERACT_AT}), resolved at the end of its client tick like an
 * attack: where the client's own hit point puts the target against every legitimate view of it. Reused by
 * {@code AttackQueue}; listeners must copy what they keep.
 */
public final class HitPointResult {

    /** Whether the click could be judged; the same reasons as {@link AttackResult.Status}. */
    public AttackResult.Status status = AttackResult.Status.OK;
    public int targetId;
    public long arrivalNanos;
    /** The hit point relative to the target's position on the client, as sent. */
    public float hitX;
    public float hitY;
    public float hitZ;
    /** {@link AttackGeometry#hitPointRayResidual}: 0 when a legitimate look ray passes through the hit point. */
    public double rayResidual;
    /** {@link AttackGeometry#hitPointOutsidePlayerBox}: 0 when the hit point is within the vanilla grown box. */
    public double outsideBox;
    /** True if the attacker's last movement packet omitted its position (the eye is within 0.03 of it). */
    public boolean attackerPositionApproximate;
    /** Number of client views of the target (branches) tried. */
    public int targetCandidates;
    /** True if the client may be in spectator mode (a right click there is no real interaction). */
    public boolean spectatorPossible;

    public void reset() {
        status = AttackResult.Status.OK;
        rayResidual = 0.0D;
        outsideBox = 0.0D;
        attackerPositionApproximate = false;
        targetCandidates = 0;
        spectatorPossible = false;
    }
}
