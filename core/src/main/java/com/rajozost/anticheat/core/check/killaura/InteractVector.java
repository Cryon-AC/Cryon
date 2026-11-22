package com.rajozost.anticheat.core.check.killaura;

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
