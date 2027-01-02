package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * Where a right click's hit point ({@code C02 INTERACT_AT}, relative to the target's position on the client) lies on the
 * target's box, whatever the attacker's look. What needs the eye or the look: {@link AttackGeometry}.
 */
public final class HitPoints {

    /** Float rounding of a right click's relative hit point (a float of a value up to the reach, about 3e-7). */
    public static final double SLACK = 1.0e-5D;
    /** Float rounding of a face value of the box (0.30000001192 + 0.10000000149 rounds to 0.4f) is far below this. */
    private static final double SURFACE_EPSILON = 1.0e-4D;

    /** The farthest a box-moving reach is taken to move the box (reach 4.5). */
    static final double MAX_INSIDE_MOVE = 1.5D;

    /** Half width and height of a dying or sleeping player's box ({@code setSize(0.2F, 0.2F)}). */
    private static final double DEAD_HALF_WIDTH = (double) (0.2F / 2.0F);
    private static final double DEAD_HEIGHT = (double) 0.2F;

    /**
     * Direction slack of {@link HitPointGeometry#movedBox} in radians, on top of the views' own
     * uncertainty: a client may move the box along a line from a slightly different position (its interpolated one, the
     * previous tick's: up to about a sprinting tick, 0.3 blocks at 3 blocks).
     */
    static final double MOVE_DIRECTION_SLACK = 0.1D;
    /** Farther than this a box is not moved: such a hit point is made up ({@code AutoBlockD}). */
    public static final double MAX_MOVE = 3.0D;

    private HitPoints() {
    }

    static boolean finite(float x, float y, float z) {
        return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z);
    }

    /**
     * HitboxD: how far a right click's hit point (relative to the target's position on the client) lies outside a
     * player's vanilla box ({@code half} and {@code height}: {@code TrackedPlayer.halfWidth} and {@code height}, the
     * crouching one for a 1.14+ viewer, scaled by a 1.20.5+ server's {@code scale} attribute) grown by the pick border
     * ({@link AttackGeometry#border()}), the box {@code getMouseOver} intersects. The hit
     * point is on that box's surface (the exit face when the eye is inside it), or inside it when the client shows a
     * smaller box (a dead or sleeping player), never outside. Rounded to the float the packet carries, less
     * {@link #SLACK} and {@code rounding} ({@code Translation.hitPointRounding}); never below 0; infinite for a hit
     * point that is not a finite number.
     */
    public static double outside(float hitX, float hitY, float hitZ, double rounding, double border, double half,
                                 double height) {
        if (!finite(hitX, hitY, hitZ)) {
            return Double.POSITIVE_INFINITY;
        }
        double side = half + border;
        double out = Math.max(Math.abs(hitX) - side, Math.abs(hitZ) - side);
        out = Math.max(out, Math.max(hitY - (height + border), -border - hitY));
        return Math.max(0.0D, out - SLACK - rounding);
    }

    /**
     * The face of the vanilla box (0: x, 1: y, 2: z) a right click's hit point lies farthest beyond, for
     * {@link #outside}; -1 for a point that is not finite.
     */
    public static int outsideAxis(float hitX, float hitY, float hitZ, double border, double half, double height) {
        if (!finite(hitX, hitY, hitZ)) {
            return -1;
        }
        double side = half + border;
        double x = Math.abs(hitX) - side;
        double y = Math.max(hitY - (height + border), -border - hitY);
        double z = Math.abs(hitZ) - side;
        return x >= y && x >= z ? 0 : y >= z ? 1 : 2;
    }

    /**
     * A right click's hit point (relative to the target's position on the client) that no ray-traced box gives: not a
     * finite number, inside the vanilla box grown by {@code border} without lying on its surface or on the shrunk box of
     * a dying or sleeping player ({@code EntityPlayer.onDeath}, {@code trySleep}: 0.2 x 0.2), or so far outside it that
     * no grown or moved box reaches ({@link #MAX_MOVE}). Auras' "interact" AutoBlock sends such points: (0, 0, 0), the
     * target's absolute position. Every other point is the surface of some box a client traced, the vanilla one or a
     * grown or moved one (HitboxD, ReachD).
     */
    public static boolean madeUp(float hitX, float hitY, float hitZ, double rounding, double border, double half,
                                 double height) {
        if (!finite(hitX, hitY, hitZ)) {
            return true;
        }
        double out = outside(hitX, hitY, hitZ, rounding, border, half, height);
        if (out > 0.0D) {
            return out > MAX_MOVE;
        }
        return !onSurface(hitX, hitY, hitZ, half + border, -border, height + border, rounding)
                && !onSurface(hitX, hitY, hitZ, DEAD_HALF_WIDTH + border, -border, DEAD_HEIGHT + border,
                rounding);
    }

    /**
     * As {@link #madeUp(float, float, float, double, double, double, double)} for a target whose pose and scale the
     * server tells ({@link TrackedPlayer#sized}): inside the box of those, only on its surface, and anywhere in the
     * larger box while the client may show either. {@code near}: {@link #eyeMayBeInMovedBox}.
     */
    public static boolean madeUp(float hitX, float hitY, float hitZ, double rounding, TrackedPlayer target,
                                 boolean near) {
        if (!finite(hitX, hitY, hitZ)) {
            return true;
        }
        double half = target.halfWidth();
        double height = target.height();
        double out = Math.max(Math.max(Math.abs(hitX), Math.abs(hitZ)) - half, Math.max(hitY - height, -hitY))
                - rounding;
        if (out > SLACK) {
            return out - SLACK > MAX_MOVE;
        }
        return !near && !target.sizeChanging() && !onSurface(hitX, hitY, hitZ, half, 0.0D, height, rounding);
    }

    /**
     * Whether the attacker stands close enough to some client view of the target that its eye may be inside the target's
     * box moved towards it by up to {@link #MAX_INSIDE_MOVE}: the client's ray then leaves that box through its far face,
     * which lies inside the vanilla box ({@link #madeUp} cannot tell such a point from a made-up one).
     */
    public static boolean eyeMayBeInMovedBox(double attackerX, double attackerZ, TrackedPlayer target) {
        double reach = target.halfWidth() + Aabb.COLLISION_BORDER + MAX_INSIDE_MOVE;
        for (int c = 0; c < target.branchCount(); c++) {
            double dx = Math.abs(attackerX - target.branchX(c));
            double dz = Math.abs(attackerZ - target.branchZ(c));
            if (Math.max(dx, dz) - target.branchRadius(c) < reach) {
                return true;
            }
        }
        return false;
    }

    private static boolean onSurface(double x, double y, double z, double half, double low, double high,
                                     double rounding) {
        double epsilon = SURFACE_EPSILON + rounding;
        if (!(Math.abs(x) <= half + epsilon && Math.abs(z) <= half + epsilon && y >= low - epsilon
                && y <= high + epsilon)) {
            return false;
        }
        return Math.abs(Math.abs(x) - half) <= epsilon || Math.abs(Math.abs(z) - half) <= epsilon
                || Math.abs(y - low) <= epsilon || Math.abs(y - high) <= epsilon;
    }

    /**
     * The shortest move {@code m >= 0} along the unit {@code (dx, dy, dz)} that takes the point into the box
     * {@code [-half, half] x [bottom, top] x [-half, half]} when the line may be off by {@code angle} per block moved
     * horizontally and {@code angleY} vertically: {@code p + m d} within the box grown by {@code m angle}. Per axis two
     * linear bounds on {@code m}; infinite when they leave none.
     */
    static double movedEntry(double px, double py, double pz, double dx, double dy, double dz, double angle,
                             double angleY, double half, double bottom, double top) {
        double low = Math.max(minMove(px, dx, angle, -half, half), Math.max(minMove(py, dy, angleY, bottom, top),
                minMove(pz, dz, angle, -half, half)));
        double high = Math.min(maxMove(px, dx, angle, -half, half), Math.min(maxMove(py, dy, angleY, bottom, top),
                maxMove(pz, dz, angle, -half, half)));
        return low <= high ? low : Double.POSITIVE_INFINITY;
    }

    /** Lower bound of {@link #movedEntry} on one axis: {@code p + m (d - a) <= max}, {@code p + m (d + a) >= min}. */
    private static double minMove(double p, double d, double a, double min, double max) {
        double m = 0.0D;
        double k = d - a;
        if (k < 0.0D) {
            m = Math.max(m, (max - p) / k);
        } else if (k == 0.0D && p > max) {
            return Double.POSITIVE_INFINITY;
        }
        k = d + a;
        if (k > 0.0D) {
            m = Math.max(m, (min - p) / k);
        } else if (k == 0.0D && p < min) {
            return Double.POSITIVE_INFINITY;
        }
        return m;
    }

    /** Upper bound of {@link #movedEntry} on one axis (see {@link #minMove}). */
    private static double maxMove(double p, double d, double a, double min, double max) {
        double m = MAX_MOVE;
        double k = d - a;
        if (k > 0.0D) {
            m = Math.min(m, (max - p) / k);
        }
        k = d + a;
        if (k < 0.0D) {
            m = Math.min(m, (min - p) / k);
        }
        return m;
    }
}
