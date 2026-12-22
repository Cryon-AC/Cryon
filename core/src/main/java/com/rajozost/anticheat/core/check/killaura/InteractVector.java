package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * Where a 1.8.9 client's {@code C02 INTERACT_AT} hit point can lie on another player.
 *
 * <p>The client sends the point where its look ray met the player's box, minus the player's position
 * ({@code PlayerControllerMP.isPlayerRightClickingOnEntity}), as floats. The point comes from
 * {@code EntityRenderer.getMouseOver}: {@code calculateIntercept} of the ray with the box expanded by
 * {@code getCollisionBorderSize()} (0.1), so it always lies on a face of that box, also when the eye is inside it (the
 * ray reaches 4.5 or 5 blocks, so it always leaves the box). The box is built around the position
 * ({@code Entity.setPosition}): 0.6 wide and 1.8 high, so relative to the position the expanded box is x and z in
 * [-0.4, 0.4] and y in [-0.1, 1.9]. A dying or sleeping player is shrunk to 0.2 x 0.2 and placed again
 * ({@code EntityPlayer.onDeath}, {@code trySleep}): x and z in [-0.2, 0.2], y in [-0.1, 0.3]. The position does not
 * matter, so the check needs no model of where the client saw the player.
 */
final class InteractVector {

    /** Float rounding of the face values (0.30000001192 + 0.10000000149 rounds to 0.4f) is far below this. */
    static final double EPSILON = 1.0E-4D;

    private InteractVector() {
    }

    /**
     * True if no ray-traced box gives {@code (x, y, z)}: inside the box off its surface, far outside it, or not a number
     * ({@link AttackGeometry#hitPointMadeUp}). A point outside the box that a grown or moved box gives is a Hitboxes or a
     * box-moving Reach module, judged with the geometry by HitboxD and ReachD.
     */
    static boolean madeUp(float x, float y, float z) {
        return AttackGeometry.hitPointMadeUp(x, y, z, Aabb.COLLISION_BORDER, Aabb.PLAYER_HALF_WIDTH,
                Aabb.PLAYER_HEIGHT);
    }

    /**
     * As {@link #madeUp}, but a point inside the box counts only when the attacker stands too far away for its eye to be
     * inside the box moved towards it ({@code near} false, {@link AttackGeometry#eyeMayBeInMovedBox}): a box-moving reach
     * then leaves the box through its far face, inside the vanilla box.
     */
    static boolean madeUp(float x, float y, float z, boolean near) {
        if (!madeUp(x, y, z)) {
            return false;
        }
        return !near || !(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z))
                || AttackGeometry.hitPointOutsidePlayerBox(x, y, z, Aabb.COLLISION_BORDER, Aabb.PLAYER_HALF_WIDTH,
                Aabb.PLAYER_HEIGHT) > 0.0D;
    }

    /**
     * As {@link #madeUp(float, float, float, boolean)} for the client's release. 1.9+ picks the box without the 1.8
     * margin ({@link Protocols#pickBorder}; items of 1.21.11+ bring their own 0.1), and other players also have the
     * lower boxes of their poses: 1.65 and 1.5 sneaking, 0.6 swimming or gliding. A ray that starts inside the box gives
     * the eye itself from 1.13 on, so a {@code near} attacker's point inside it proves nothing.
     */
    static boolean madeUp(int protocol, float x, float y, float z, boolean near) {
        if (!Protocols.newerThan18(protocol)) {
            return madeUp(x, y, z, near);
        }
        double border = Protocols.pickBorder(protocol);
        if (!AttackGeometry.hitPointMadeUp(x, y, z, border, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT)) {
            return false;
        }
        if (!(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z))
                || AttackGeometry.hitPointOutsidePlayerBox(x, y, z, border, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT) > 0.0D) {
            return true;
        }
        if (near) {
            return false;
        }
        for (double height : LOW_POSES) {
            if (Math.abs(y - height - border) <= EPSILON
                    || protocol >= Protocols.V1_21_11 && Math.abs(y - height - Aabb.COLLISION_BORDER) <= EPSILON) {
                return false;
            }
        }
        return true;
    }

    /**
     * As {@link #madeUp(int, float, float, float, boolean)} for the box the client shows {@code target} with: a 1.20.5+
     * server scales players ({@code scale} attribute). While the client may still show the box before the last one, a
     * point inside the larger of the two proves nothing.
     */
    static boolean madeUp(int protocol, float x, float y, float z, boolean near, TrackedPlayer target) {
        double half = target.halfWidth();
        if (half == Aabb.PLAYER_HALF_WIDTH && !target.resizing()) {
            return madeUp(protocol, x, y, z, near);
        }
        double border = Protocols.pickBorder(protocol);
        double height = target.height();
        return AttackGeometry.hitPointMadeUp(x, y, z, border, half, height) && (!near && !target.resizing()
                || AttackGeometry.hitPointOutsidePlayerBox(x, y, z, border, half, height) > 0.0D);
    }

    /** Heights of another 1.9+ player's box when it does not stand. */
    private static final double[] LOW_POSES = {(double) 1.65F, 1.5D, (double) 0.6F};

    /** True if {@code (x, y, z)} lies on the surface of a living or a shrunk (dying, sleeping) player's box. */
    static boolean onPlayerBox(float x, float y, float z) {
        return onBox(x, y, z, 0.4D, -0.1D, 1.9D) || onBox(x, y, z, 0.2D, -0.1D, 0.3D);
    }

    private static boolean onBox(double x, double y, double z, double half, double low, double high) {
        if (!(Math.abs(x) <= half + EPSILON && Math.abs(z) <= half + EPSILON && y >= low - EPSILON
                && y <= high + EPSILON)) {
            return false; // also NaN
        }
        return Math.abs(Math.abs(x) - half) <= EPSILON || Math.abs(Math.abs(z) - half) <= EPSILON
                || Math.abs(y - low) <= EPSILON || Math.abs(y - high) <= EPSILON;
    }
}
