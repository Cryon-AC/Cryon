package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * Geometry of one right click on a player ({@code C02 INTERACT_AT}), resolved at the end of its client tick like an
 * attack: where the client's own hit point puts the target against every legitimate view of it. Reused by
 * {@code AttackQueue}; listeners must copy what they keep.
 */
public final class HitPointResult {

    /** Whether the click could be judged; the same reasons as {@link AttackResult.Status}. */
    public AttackResult.Status status = AttackResult.Status.OK;
    public int targetId;
    /** The hit point relative to the target's position on the client, as sent. */
    public float hitX;
    public float hitY;
    public float hitZ;
    /** The farthest that may be from the client's own ({@code Translation.hitPointRounding}). */
    public double rounding;
    /** When it arrived, and the last of our transactions the client had answered then. */
    public long nanos;
    public long acked;
    /** {@link HitPointGeometry#offRays}: 0 when a legitimate look ray passes through the hit point. */
    public double rayResidual;
    /** {@link HitPoints#outside}: 0 when the hit point is within the vanilla grown box. */
    public double outsideBox;
    /**
     * {@link HitPointGeometry#movedBox} when {@link #outsideBox} is over 0: how far a box moved towards the
     * attacker puts the hit point on it; infinite when only a grown box does. 0 otherwise.
     */
    public double movedBox;
    /**
     * ReachC's distance beyond reach, judged when the click arrived ({@code PickBounds.interactExcess}); NaN when it
     * could not be judged then.
     */
    public double arrivalReachExcess = Double.NaN;
    /** True if the attacker's last movement packet omitted its position (the eye is within 0.03 of it). */
    public boolean attackerPositionApproximate;
    /** The client may have picked with a spear, whose ray begins 2 blocks from the eye, maybe inside the box. */
    public boolean spear;
    /** True if the client may be in spectator mode (a right click there is no real interaction). */
    public boolean spectatorPossible;
    /**
     * The box the client's pick traced, for {@link HitPoints#madeUp} and
     * {@link HitPoints#outsideAxis}: its release's pick border ({@link AttackGeometry#border()}) and the target's
     * half width and height as the client shows it ({@code TrackedPlayer.halfWidth}, {@code height}). 1.8's until set.
     */
    public double border = Aabb.COLLISION_BORDER;
    public double halfWidth = Aabb.PLAYER_HALF_WIDTH;
    public double height = Aabb.PLAYER_HEIGHT;

    public void reset() {
        status = AttackResult.Status.OK;
        rayResidual = 0.0D;
        outsideBox = 0.0D;
        movedBox = 0.0D;
        arrivalReachExcess = Double.NaN;
        attackerPositionApproximate = false;
        spectatorPossible = false;
        spear = false;
        border = Aabb.COLLISION_BORDER;
        halfWidth = Aabb.PLAYER_HALF_WIDTH;
        height = Aabb.PLAYER_HEIGHT;
    }
}
