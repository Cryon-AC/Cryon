package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.combat.HitPoints;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * Where a client's {@code C02 INTERACT_AT} hit point can lie on another player. It is the point where the look ray met
 * the player's box, minus the player's position ({@code PlayerControllerMP.isPlayerRightClickingOnEntity}), as floats:
 * always on a face of the box grown by the pick border, also when the eye is inside it. The position does not matter,
 * so the check needs no model of where the client saw the player.
 *
 * <p>1.9+ picks without the 1.8 border ({@link Protocols#pickBorder}; items of 1.21.11+ bring their own 0.1), and other
 * players also have the lower boxes of their poses.
 */
final class InteractVector {

    /** Float rounding of the face values (0.30000001192 + 0.10000000149 rounds to 0.4f) is far below this. */
    private static final double EPSILON = 1.0E-4D;
    /** Heights of another 1.9+ player's box when it does not stand: sneaking, and swimming or gliding. */
    private static final double[] LOW_POSES = {(double) 1.65F, 1.5D, (double) 0.6F};

    private InteractVector() {
    }

    /**
     * True if no ray-traced box gives {@code (x, y, z)}: inside the box off its surface, far outside it, or not a
     * number ({@link HitPoints#madeUp}). A point outside the box that a grown or moved box gives is a
     * Hitboxes or a box-moving Reach module, judged by HitboxD and ReachD. {@code near} ({@link
     * HitPoints#eyeMayBeInMovedBox}): such a box may hold the eye, and the ray then leaves it through its far
     * face, inside the vanilla box; from 1.13 on a ray that starts inside the box gives the eye itself. A point inside
     * proves nothing then.
     */
    static boolean madeUp(int protocol, float x, float y, float z, double rounding, boolean near) {
        double border = Protocols.pickBorder(protocol);
        if (!HitPoints.madeUp(x, y, z, rounding, border, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT)) {
            return false;
        }
        if (HitPoints.outside(x, y, z, rounding, border, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT)
                > 0.0D) {
            return true;
        }
        return !near && !(Protocols.newerThan18(protocol) && onLowPose(protocol, y, border, EPSILON + rounding));
    }

    private static boolean onLowPose(int protocol, float y, double border, double epsilon) {
        for (double height : LOW_POSES) {
            if (Math.abs(y - height - border) <= epsilon
                    || protocol >= Protocols.V1_21_11 && Math.abs(y - height - Aabb.COLLISION_BORDER) <= epsilon) {
                return true;
            }
        }
        return false;
    }

    /**
     * As above on {@code target}: a modern server tells its pose and scale, so its box is known. Only for clients that
     * apply them: one before 1.20.5 has no scale and shows an unscaled box, so KillAura must not judge its points on a
     * scaled target (it is not attached for them, {@code CheckRegistry.attachModern}).
     */
    static boolean madeUp(int protocol, TrackedPlayer target, float x, float y, float z, double rounding,
                          boolean near) {
        return target.sized() ? HitPoints.madeUp(x, y, z, rounding, target, near)
                : madeUp(protocol, x, y, z, rounding, near);
    }
}
