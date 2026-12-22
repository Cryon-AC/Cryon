package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * Evaluates where an attack could legitimately have come from. Allocation-free; one instance per player context.
 *
 * <h2>Interpretations</h2>
 * The 1.8.9 client picks its target in {@code EntityRenderer.getMouseOver(1.0F)} at the start of the tick in which the
 * click is processed ({@code Minecraft.runTick}):
 * <ul>
 *   <li>Eye: the player's position at the end of the previous tick, i.e. the last reported position, plus 1.62 (1.54
 *       when sneaking). If that packet omitted the position, the true position is within 0.03 of the last one.</li>
 *   <li>Yaw: vanilla uses {@code rotationYawHead}, which is only updated during the tick, so it is the yaw sent in the
 *       previous tick. Clients with a "mouse delay fix" use the current yaw, which is sent in the flying packet that
 *       ends this tick. Both are candidates.</li>
 *   <li>Pitch: the live pitch, which is the one sent at the end of this tick, with every yaw candidate. Only rotations a
 *       client really holds are tried, never the previous pitch with another yaw (corpus and all traces: 0 legit
 *       failures either way, review 2026-12-06).</li>
 *   <li>Target: every candidate client-side position from {@link TrackedPlayer}, with the box expanded by the
 *       collision border (0.1).</li>
 * </ul>
 * Distances are measured exactly like the client: from the eye to where the ray enters the expanded box, 0 if the eye
 * is inside. Trig/float error is covered by expanding the box further, and an omitted position by growing it by a
 * ball of {@link SelfState#OMITTED_POSITION_RADIUS} (every eye within that distance), which can only shorten distances
 * (favourable to the player).
 *
 * <h2>Newer clients (ViaVersion)</h2>
 * {@link #setVersion} switches these facts to the client's release (docs/CLIENT-1.9.md): no border from 1.9, the
 * crouching eye 1.27 from 1.14 and the swimming eye 0.4 from 1.13 ({@link #setPose}), the current rotation only from
 * 1.11, the 1.13+ look formula, the 2.0E-4 omission from 1.18.2, and for 1.9-1.21.1, which skip idle ticks, an eye
 * that is never exact and the previous tick's whole rotation as a further look.
 */
public final class AttackGeometry {

    /**
     * Slack for float rounding and non-vanilla trig at reach distances (about 1 mrad at 4 blocks), for the wall checks,
     * which only try the vanilla look vector.
     */
    public static final double NUMERIC_SLACK = 0.005D;
    /**
     * Reach/Hitbox slack. Every trig implementation is tried exactly ({@link #TRIG_VANILLA}, {@link #TRIG_FAST},
     * {@link #TRIG_PRECISE}, {@link #TRIG_MODERN}), the eye, the target's interpolated position and the box are the client's own doubles,
     * so only the order of double operations in the ray test differs from {@code AxisAlignedBB.calculateIntercept}
     * (about 1e-15 at reach distance). 1e-6 covers that with a wide margin; see docs/checks/reach-hitbox.md.
     */
    public static final double REACH_SLACK = 1.0e-6D;
    public static final int TRIG_VANILLA = 0;
    public static final int TRIG_FAST = 1;
    public static final int TRIG_PRECISE = 2;
    /** Lunar's newer Fast Math table ({@code ModernFastMath}). */
    public static final int TRIG_MODERN = 3;
    public static final int ALL_TRIG = (1 << TRIG_VANILLA) | (1 << TRIG_FAST) | (1 << TRIG_PRECISE) | (1 << TRIG_MODERN);
    /** Research hooks (ReachStatsTest): trig implementations tried (bit per TRIG_*) and the Reach/Hitbox slack. */
    public static int trigModes = ALL_TRIG;
    public static double reachSlack = REACH_SLACK;
    private static final double MAX_EXPANSION = 3.0D;
    private static final double EXPANSION_PRECISION = 1.0e-4D;

    private final Aabb box = new Aabb();
    private final Aabb tight = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb rounded = new Aabb();
    private final Vec3 look = new Vec3();
    private final float[] yaws = new float[3];
    /** Every look {@link #looks} can add: three yaw candidates, the tick-ending and the 1.9-1.21.1 rotation, per trig. */
    private static final int MAX_LOOKS = 5 * LookVector.TRIG_VARIANTS;
    private final double[] lookX = new double[MAX_LOOKS];
    private final double[] lookY = new double[MAX_LOOKS];
    private final double[] lookZ = new double[MAX_LOOKS];
    /** Per entry of {@link #lookX}: the interpretations ({@link #interpretation}) that produce that look vector. */
    private final int[] lookMask = new int[MAX_LOOKS];
    private final double[] eyeHeights = new double[3];
    /** The rotations (float bits) and trig modes the look vectors were last computed for; -1 count: none. */
    private final int[] lookKey = new int[6];
    private int lookModes;
    private int cachedLooks = -1;
    /** The swimming pose's eye height (1.13+). */
    public static final double SWIM_EYE_HEIGHT = (double) 0.4F;

    // Facts of the client's release (setVersion); the defaults are 1.8's.
    private double border = Aabb.COLLISION_BORDER;
    private double sneakEye = SelfState.EYE_HEIGHT_SNEAKING;
    private double omittedRadius = SelfState.OMITTED_POSITION_RADIUS;
    private int lookFormula = LookVector.FORMULA_LEGACY;
    private boolean headYaw = true;
    private boolean skipsTicks;
    /** {@link #setTickProven}: the attacks evaluated next were made in the tick right after the last reported one. */
    private boolean tickProven;
    private boolean swims;
    private boolean flyingShiftStands;
    // The attacker's pose facts for the next evaluation (setPose).
    private boolean swimPossible;
    private boolean standPossible;

    /**
     * Uses the facts of the client's release ({@link Protocols}); 47 (1.8) and the 1.7 ones restore the defaults.
     * {@code tickEnd}: each tick ends with a flying packet ({@link Protocols#skipsTicks}).
     */
    public void setVersion(int protocol, boolean tickEnd) {
        border = Protocols.pickBorder(protocol);
        sneakEye = Protocols.sneakEyeHeight(protocol);
        omittedRadius = Protocols.movementThreshold(protocol);
        lookFormula = Protocols.lookFormula(protocol);
        headYaw = Protocols.picksWithHeadYaw(protocol);
        skipsTicks = Protocols.skipsTicks(protocol, tickEnd);
        swims = Protocols.swims(protocol);
        flyingShiftStands = Protocols.flyingShiftStands(protocol);
        cachedLooks = -1;
    }

    /**
     * Pose facts for the evaluations that follow: {@code sprintPossible} if the client may sprint (a 1.13+ client then
     * may swim, eye 0.4), {@code mayFly} if it may fly (a 1.14+ client then may stand while shift is down).
     */
    public void setPose(boolean sprintPossible, boolean mayFly) {
        swimPossible = swims && sprintPossible;
        standPossible = flyingShiftStands && mayFly;
    }

    /** The release's pick border: 0.1 up to 1.8, 0 from 1.9. */
    public double border() {
        return border;
    }

    /**
     * For a client that sends no packet for an idle tick ({@link Protocols#skipsTicks}): whether the attacks evaluated
     * next were made in the tick that ends with the flying packet being handled, the tick right after the one the
     * previous flying packet ended ({@code PlayerContext.tickGap() == 0}: no tick can have run without a packet in
     * between, by its timing or its move). Then the pick's eye is where the previous tick ended and its rotation the
     * one of this tick, as on 1.8. The bound the entity model already follows: with no skipped tick it follows none.
     * Reset to false after each resolve, so attacks judged at arrival or at a use packet keep the wider eye and look.
     */
    public void setTickProven(boolean proven) {
        if (proven != tickProven) {
            tickProven = proven;
            cachedLooks = -1;
        }
    }

    /**
     * Whether the eye is exactly the reported position: for a client that sends no packet for an idle tick
     * ({@link Protocols#skipsTicks}) only in a tick proven to follow the reported one ({@link #setTickProven}); else the
     * eye may have moved by less than the omission threshold since.
     */
    public boolean exact(boolean positionExact) {
        return positionExact && (!skipsTicks || tickProven);
    }

    private double omission(boolean positionExact) {
        return exact(positionExact) ? 0.0D : omittedRadius;
    }

    /**
     * Fills {@link #eyeHeights} with the eye heights the client may have picked with: the one of its sneak state, both
     * while that state is uncertain or a 1.14+ client may fly, and the swimming one while it may swim. Returns how many.
     */
    private int eyes(boolean sneaking, boolean sneakUncertain) {
        int n;
        if (sneakUncertain || sneaking && standPossible) {
            eyeHeights[0] = SelfState.EYE_HEIGHT;
            eyeHeights[1] = sneakEye;
            n = 2;
        } else {
            eyeHeights[0] = sneaking ? sneakEye : SelfState.EYE_HEIGHT;
            n = 1;
        }
        if (swimPossible) {
            eyeHeights[n++] = SWIM_EYE_HEIGHT;
        }
        return n;
    }

    /**
     * Rotation-free lower bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye
     * heights of its sneak state ({@link #evaluate}'s) and every target candidate, including the omission slack and
     * {@link #REACH_SLACK}. Usable when the attack arrives, before the rotation of its tick is known: no legitimate hit
     * can be farther than the reach limit plus this.
     */
    public double minPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                   boolean sneaking, boolean sneakUncertain, TrackedPlayer target) {
        double slack = omission(positionExact) + reachSlack;
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            // The border grows the box, not the distance: near an edge or corner the grown box is closer than
            // (distance to the tight box - border).
            target.branchBox(c, tight).expand(target.branchRadius(c) + border);
            for (int e = 0; e < eyeCount; e++) {
                best = Math.min(best,
                        Intersections.pointDistance(eyeBaseX, eyeBaseY + eyeHeights[e], eyeBaseZ, tight) - slack);
            }
        }
        return Math.max(0.0D, best);
    }

    /**
     * Rotation-free upper bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye heights
     * and every target candidate: at most the reach limit when the target was certainly within reach. A client that
     * skips idle ticks may stand up to the omission threshold off its last sent position.
     */
    public double maxPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean sneaking,
                                   boolean sneakUncertain, TrackedPlayer target) {
        int eyeCount = eyes(sneaking, sneakUncertain);
        double most = 0.0D;
        for (int c = 0; c < target.branchCount(); c++) {
            target.certainBox(c, tight).expand(border);
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                most = Math.max(most,
                        Intersections.pointDistance(eyeBaseX, eyeBaseY + eyeHeights[e], eyeBaseZ, tight) + radius);
            }
        }
        return skipsTicks ? most + omittedRadius : most;
    }

    /**
     * As {@link #minPointDistance} for a {@link TrackedPlayer#degraded} target, whose branches no longer hold every
     * position the client can show: the distance to {@link TrackedPlayer#hullBox} (grown by the border), which does.
     * NaN if the target is not degraded.
     */
    public double hullPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                    boolean sneaking, boolean sneakUncertain, TrackedPlayer target) {
        if (!target.hullBox(tight)) {
            return Double.NaN;
        }
        tight.expand(border);
        double slack = omission(positionExact) + reachSlack;
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Double.POSITIVE_INFINITY;
        for (int e = 0; e < eyeCount; e++) {
            best = Math.min(best,
                    Intersections.pointDistance(eyeBaseX, eyeBaseY + eyeHeights[e], eyeBaseZ, tight) - slack);
        }
        return Math.max(0.0D, best);
    }

    /**
     * Lowest and highest eye height the client may have picked with in its sneak state ({@link #evaluate}'s), in
     * {@code out[0]} and {@code out[1]}.
     */
    public void eyeRange(boolean sneaking, boolean sneakUncertain, double[] out) {
        int n = eyes(sneaking, sneakUncertain);
        double lo = eyeHeights[0];
        double hi = eyeHeights[0];
        for (int e = 1; e < n; e++) {
            lo = Math.min(lo, eyeHeights[e]);
            hi = Math.max(hi, eyeHeights[e]);
        }
        out[0] = lo;
        out[1] = hi;
    }

    /**
     * Rotation-free lower bound on the distance from any eye in the box {@code eye} (min x, y, z, max x, y, z of eye
     * points) to the hitbox {@code minX..maxZ} grown by the pick border, less {@code slack} and {@link #reachSlack}: the
     * gap between the two boxes on each axis. For eyes and targets only known to lie in a box (a rider: its vehicle's
     * tracked positions). No allocation.
     */
    public double boxPointDistance(double[] eye, double slack, double minX, double minY, double minZ, double maxX,
                                   double maxY, double maxZ) {
        double gx = Math.max(0.0D, Math.max(minX - border - eye[3], eye[0] - maxX - border));
        double gy = Math.max(0.0D, Math.max(minY - border - eye[4], eye[1] - maxY - border));
        double gz = Math.max(0.0D, Math.max(minZ - border - eye[5], eye[2] - maxZ - border));
        return Math.max(0.0D, Math.sqrt(gx * gx + gy * gy + gz * gz) - slack - reachSlack);
    }

    /** The omission slack of the attacker's eye: 0 for an exact position, else the movement threshold. */
    public double omissionSlack(boolean positionExact) {
        return omission(positionExact);
    }

    /**
     * Smallest distance from the eye heights of the sneak state ({@link #evaluate}'s) to a right click's hit point
     * ({@code C02 INTERACT_AT}, relative to the target's position on the client) over every target candidate, less each
     * candidate's radius, the omission slack, {@link #reachSlack} and {@link #HIT_POINT_SLACK}. The client's mouse-over
     * puts the hit point on its look ray at most the entity reach from the eye, so a legitimate value never exceeds it.
     * A hit point that is not a finite number (no client computes one) is infinitely far.
     */
    public double minHitPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      TrackedPlayer target, float hitX, float hitY, float hitZ) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return Double.POSITIVE_INFINITY;
        }
        double slack = omission(positionExact) + reachSlack + HIT_POINT_SLACK;
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double dx = target.branchX(c) + hitX - eyeBaseX;
            double dz = target.branchZ(c) + hitZ - eyeBaseZ;
            double py = target.branchY(c) + hitY - eyeBaseY;
            double flat = dx * dx + dz * dz;
            for (int e = 0; e < eyeCount; e++) {
                double dy = py - eyeHeights[e];
                best = Math.min(best, Math.sqrt(flat + dy * dy) - target.branchRadius(c) - slack);
            }
        }
        return Math.max(0.0D, best);
    }

    /**
     * MisplaceA: distance from a right click's hit point ({@code C02 INTERACT_AT}, relative to the target's position on
     * the client) to the nearest legitimate look ray, over every client view of the target (branch), both eye heights
     * when the sneak state is uncertain and every look candidate of {@link #evaluate}, less the branch radius, the
     * omission slack and {@link #HIT_POINT_SLACK}; never below 0. {@code getMouseOver} puts the hit point on the ray
     * from the eye ({@code calculateIntercept} of the segment eye to eye + look x block reach), so for a legitimate
     * client branch position + hit point lies on one of these rays (in front of the eye). A shown target moved by
     * {@code d} is off by the part of {@code d} across the ray.
     */
    public double hitPointRayResidual(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      float prevYaw, float prevPitch, float curYaw, float curPitch,
                                      float tickYaw, float tickPitch, TrackedPlayer target,
                                      float hitX, float hitY, float hitZ) {
        double slack = omission(positionExact) + reachSlack + HIT_POINT_SLACK;
        int eyeCount = eyes(sneaking, sneakUncertain);
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double hx = target.branchX(c) + hitX - eyeBaseX;
            double hz = target.branchZ(c) + hitZ - eyeBaseZ;
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                double hy = target.branchY(c) + hitY - eyeBaseY - eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double lx = lookX[l];
                    double ly = lookY[l];
                    double lz = lookZ[l];
                    double along = hx * lx + hy * ly + hz * lz;
                    double off;
                    if (along <= 0.0D) {
                        off = Math.sqrt(hx * hx + hy * hy + hz * hz);
                    } else {
                        // |h x l| / |l|: the look vector is unit only to float precision.
                        double cx = hy * lz - hz * ly;
                        double cy = hz * lx - hx * lz;
                        double cz = hx * ly - hy * lx;
                        off = Math.sqrt((cx * cx + cy * cy + cz * cz) / (lx * lx + ly * ly + lz * lz));
                    }
                    off -= radius + slack;
                    if (off < best) {
                        best = off;
                    }
                }
            }
        }
        return Math.max(0.0D, best);
    }

    /**
     * HitboxD: how far a right click's hit point (relative to the target's position on the client) lies outside a
     * player's vanilla box ({@code height}: the crouching one for a 1.14+ viewer, {@code TrackedPlayer.height}) grown by
     * the pick border ({@link #border()}), the box {@code getMouseOver} intersects. The hit point is on that box's surface
     * (the exit face when the eye is inside it), or inside it when the client shows a smaller box (a dead or sleeping
     * player), never outside. Rounded to the float the packet carries, less {@link #HIT_POINT_SLACK}; never below 0;
     * infinite for a hit point that is not a finite number.
     */
    public static double hitPointOutsidePlayerBox(float hitX, float hitY, float hitZ, double border, double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return Double.POSITIVE_INFINITY;
        }
        double half = Aabb.PLAYER_HALF_WIDTH + border;
        double out = Math.max(Math.abs(hitX) - half, Math.abs(hitZ) - half);
        out = Math.max(out, Math.max(hitY - (height + border), -border - hitY));
        return Math.max(0.0D, out - HIT_POINT_SLACK);
    }

    /** Float rounding of a right click's relative hit point (a float of a value up to the reach, about 3e-7). */
    public static final double HIT_POINT_SLACK = 1.0e-5D;
    /** Float rounding of a face value of the box (0.30000001192 + 0.10000000149 rounds to 0.4f) is far below this. */
    private static final double SURFACE_EPSILON = 1.0e-4D;

    /**
     * A right click's hit point (relative to the target's position on the client) that no ray-traced box gives: not a
     * finite number, inside the vanilla box grown by {@code border} without lying on its surface or on the shrunk box of
     * a dying or sleeping player ({@code EntityPlayer.onDeath}, {@code trySleep}: 0.2 x 0.2), or so far outside it that
     * no grown or moved box reaches ({@link #MAX_MOVE}). Auras' "interact" AutoBlock sends such points: (0, 0, 0), the
     * target's absolute position. Every other point is the surface of some box a client traced, the vanilla one or a
     * grown or moved one (HitboxD, ReachD).
     */
    public static boolean hitPointMadeUp(float hitX, float hitY, float hitZ, double border, double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return true;
        }
        double out = hitPointOutsidePlayerBox(hitX, hitY, hitZ, border, height);
        if (out > 0.0D) {
            return out > MAX_MOVE;
        }
        return !onSurface(hitX, hitY, hitZ, Aabb.PLAYER_HALF_WIDTH + border, -border, height + border)
                && !onSurface(hitX, hitY, hitZ, DEAD_HALF_WIDTH + border, -border, DEAD_HEIGHT + border);
    }

    /**
     * Whether the attacker stands close enough to some client view of the target that its eye may be inside the target's
     * box moved towards it by up to {@link #MAX_INSIDE_MOVE}: the client's ray then leaves that box through its far face,
     * which lies inside the vanilla box ({@link #hitPointMadeUp} cannot tell such a point from a made-up one).
     */
    public static boolean eyeMayBeInMovedBox(double attackerX, double attackerZ, TrackedPlayer target) {
        double reach = Aabb.PLAYER_HALF_WIDTH + Aabb.COLLISION_BORDER + MAX_INSIDE_MOVE;
        for (int c = 0; c < target.branchCount(); c++) {
            double dx = Math.abs(attackerX - target.branchX(c));
            double dz = Math.abs(attackerZ - target.branchZ(c));
            if (Math.max(dx, dz) - target.branchRadius(c) < reach) {
                return true;
            }
        }
        return false;
    }

    /** The farthest a box-moving reach is taken to move the box (reach 4.5). */
    static final double MAX_INSIDE_MOVE = 1.5D;

    /** Half width and height of a dying or sleeping player's box ({@code setSize(0.2F, 0.2F)}). */
    private static final double DEAD_HALF_WIDTH = (double) (0.2F / 2.0F);
    private static final double DEAD_HEIGHT = (double) 0.2F;

    private static boolean onSurface(double x, double y, double z, double half, double low, double high) {
        if (!(Math.abs(x) <= half + SURFACE_EPSILON && Math.abs(z) <= half + SURFACE_EPSILON
                && y >= low - SURFACE_EPSILON && y <= high + SURFACE_EPSILON)) {
            return false;
        }
        return Math.abs(Math.abs(x) - half) <= SURFACE_EPSILON || Math.abs(Math.abs(z) - half) <= SURFACE_EPSILON
                || Math.abs(y - low) <= SURFACE_EPSILON || Math.abs(y - high) <= SURFACE_EPSILON;
    }

    /**
     * Direction slack of {@link #hitPointMovedBox} in radians, on top of the views' own uncertainty: a client may move the
     * box along a line from a slightly different position (its interpolated one, the previous tick's: up to about a
     * sprinting tick, 0.3 blocks at 3 blocks).
     */
    static final double MOVE_DIRECTION_SLACK = 0.1D;
    /** Farther than this a box is not moved: such a hit point is made up ({@code KillAuraJ}). */
    public static final double MAX_MOVE = 3.0D;

    /**
     * Reach by a moved box, for a right click's hit point outside the vanilla box ({@link #hitPointOutsidePlayerBox}):
     * how far the client's box can have been moved towards the attacker for the hit point (relative to the target's
     * position on the client, which such a client keeps) to lie on it, over every client view of the target and both eye
     * heights when the sneak state is uncertain. Towards the attacker is one of two lines: horizontally from the target
     * towards the attacker (as Misplace moves the whole target), or back along the ray from the eye through the hit point
     * (the box shown closer along the look). Either may be off by {@link #MOVE_DIRECTION_SLACK} plus the view's own
     * uncertainty per block moved ({@link #movedEntry}). A Reach module that moves the box (Drip Lite) leaves every hit
     * point on such a move; a grown box (Hitboxes) also puts points above, below or behind the vanilla box, where none
     * reaches. Returns the move (0 for a point on the vanilla box), {@link Double#POSITIVE_INFINITY} when no move explains
     * the point or the move is over {@link #MAX_MOVE}.
     */
    public double hitPointMovedBox(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                   boolean sneaking, boolean sneakUncertain, TrackedPlayer target,
                                   float hitX, float hitY, float hitZ) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return Double.POSITIVE_INFINITY;
        }
        double out = hitPointOutsidePlayerBox(hitX, hitY, hitZ, border, target.height());
        if (out <= 0.0D) {
            return 0.0D;
        }
        int eyeCount = eyes(sneaking, sneakUncertain);
        double omitted = omission(positionExact);
        double half = Aabb.PLAYER_HALF_WIDTH + border + HIT_POINT_SLACK;
        double bottom = -border - HIT_POINT_SLACK;
        double top = target.height() + border + HIT_POINT_SLACK;
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double ax = eyeBaseX - target.branchX(c);
            double az = eyeBaseZ - target.branchZ(c);
            double flat = Math.sqrt(ax * ax + az * az);
            double angle = MOVE_DIRECTION_SLACK + (target.branchRadius(c) + omitted) / Math.max(1.0D, flat);
            if (flat > 1.0e-6D) {
                // Horizontally away from the attacker: the box moved towards it.
                best = Math.min(best, movedEntry(hitX, hitY, hitZ, -ax / flat, 0.0D, -az / flat, angle, 0.0D,
                        half, bottom, top));
            }
            for (int e = 0; e < eyeCount; e++) {
                // On along the ray from the eye through the hit point: the box shown closer along the look.
                double rx = hitX - ax;
                double ry = hitY - (eyeBaseY + eyeHeights[e] - target.branchY(c));
                double rz = hitZ - az;
                double length = Math.sqrt(rx * rx + ry * ry + rz * rz);
                if (length > 1.0e-6D) {
                    best = Math.min(best, movedEntry(hitX, hitY, hitZ, rx / length, ry / length, rz / length, angle,
                            angle, half, bottom, top));
                }
            }
        }
        return best > MAX_MOVE ? Double.POSITIVE_INFINITY : best;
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

    /**
     * The face of the vanilla box (0: x, 1: y, 2: z) a right click's hit point lies farthest beyond, for
     * {@link #hitPointOutsidePlayerBox}; -1 for a point that is not finite.
     */
    public static int outsideAxis(float hitX, float hitY, float hitZ, double border, double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return -1;
        }
        double half = Aabb.PLAYER_HALF_WIDTH + border;
        double x = Math.abs(hitX) - half;
        double y = Math.max(hitY - (height + border), -border - hitY);
        double z = Math.abs(hitZ) - half;
        return x >= y && x >= z ? 0 : y >= z ? 1 : 2;
    }

    /**
     * Fills {@code out} for an attack on {@code target}.
     *
     * @param prevYaw   yaw reported at the end of the previous tick (vanilla interpretation)
     * @param prevPitch pitch reported at the end of the previous tick (only to tell whether a teleport answer replaced it)
     * @param curYaw    yaw reported at the end of the attack's tick
     * @param curPitch  pitch reported at the end of the attack's tick
     * @param tickYaw   yaw of the previous tick-ending packet when a teleport answer replaced {@code prevYaw} since
     *                  (the head yaw the client still aims with, client reference T6); equal to {@code prevYaw}
     *                  otherwise
     * @param tickPitch the same for pitch
     * @param reachLimit the client's entity reach (3.0, or 6.0 while it may be in creative)
     */
    public void evaluate(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                         boolean sneaking, boolean sneakUncertain,
                         float prevYaw, float prevPitch, float curYaw, float curPitch,
                         float tickYaw, float tickPitch, TrackedPlayer target, double reachLimit,
                         AttackResult out) {
        out.reset();
        out.reachLimit = reachLimit;
        out.attackerPositionApproximate = !exact(positionExact);
        out.lowResolution = target.lowResolution();
        out.prevYaw = prevYaw;
        out.prevPitch = prevPitch;
        out.curYaw = curYaw;
        out.curPitch = curPitch;
        out.tickYaw = tickYaw;
        out.tickPitch = tickPitch;

        // An omitted position puts the eye anywhere within the radius of the reported one: a ball, so the rays are
        // tested against the box grown by that ball (Intersections.rayEntryDistanceRounded), not by a cube.
        double positionSlack = omission(positionExact);
        double expansion = border + reachSlack;

        int eyeCount = eyes(sneaking, sneakUncertain);
        out.eyeX = eyeBaseX;
        out.eyeY = eyeBaseY;
        out.eyeZ = eyeBaseZ;
        out.eyeSlack = positionSlack;
        out.eyeLow = Math.min(eyeHeights[0], eyeHeights[eyeCount - 1]);
        out.eyeHigh = Math.max(eyeHeights[0], eyeHeights[eyeCount - 1]);
        // The swimming pose comes last, after one or two upright ones.
        out.eyeLowUpright = Math.min(eyeHeights[0], eyeHeights[Math.max(0, swimPossible ? eyeCount - 2 : eyeCount - 1)]);
        out.poseByWorld = swims;
        out.pickBorder = border;
        out.lookFormula = lookFormula;
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);

        int candidates = target.branchCount();
        out.targetCandidates = candidates;
        double bestExpansion = Double.POSITIVE_INFINITY;
        double bestReachExpansion = Double.POSITIVE_INFINITY;

        for (int c = 0; c < candidates; c++) {
            // A merged candidate stands for every position within its radius: grow the box by it.
            double branchRadius = target.branchRadius(c);
            target.branchBox(c, tight).expand(branchRadius);
            box.copyFrom(tight).expand(expansion);
            grown.copyFrom(tight).expand(border);

            for (int e = 0; e < eyeCount; e++) {
                double ex = eyeBaseX;
                double ey = eyeBaseY + eyeHeights[e];
                double ez = eyeBaseZ;

                // Distance to the box the ray tests (grown by the border), not the tight distance minus the border.
                double point = Intersections.pointDistance(ex, ey, ez, grown) - positionSlack;
                if (point < out.minPointDistance) {
                    out.minPointDistance = Math.max(0.0D, point);
                }

                for (int l = 0; l < lookCount; l++) {
                    double lx = lookX[l];
                    double ly = lookY[l];
                    double lz = lookZ[l];
                    double d = Intersections.rayEntryDistanceRounded(ex, ey, ez, lx, ly, lz, box, positionSlack,
                            rounded);
                    out.combinations++;
                    if (d < out.minRayDistance) {
                        out.minRayDistance = d;
                    }
                    if (l == 0 && d < out.vanillaRayDistance) {
                        out.vanillaRayDistance = d;
                    }
                    if (d != Intersections.MISS) {
                        for (int mask = lookMask[l]; mask != 0; mask &= mask - 1) {
                            int bit = Integer.numberOfTrailingZeros(mask);
                            if (d < out.interpretationRayDistance[bit]) {
                                out.interpretationRayDistance[bit] = d;
                            }
                        }
                    }
                    if (d <= reachLimit) {
                        out.reachInterpretations |= lookMask[l];
                        bestReachExpansion = 0.0D;
                    } else if (bestReachExpansion != 0.0D) {
                        double need = Intersections.requiredExpansionRounded(ex, ey, ez, lx, ly, lz,
                                box, positionSlack, reachLimit, MAX_EXPANSION, EXPANSION_PRECISION, scratch, rounded);
                        if (need < bestReachExpansion) {
                            bestReachExpansion = need;
                        }
                    }
                    if (d == Intersections.MISS) {
                        if (bestExpansion == 0.0D) {
                            continue;
                        }
                        double need = Intersections.requiredExpansionRounded(ex, ey, ez, lx, ly, lz,
                                box, positionSlack, Double.MAX_VALUE, MAX_EXPANSION, EXPANSION_PRECISION, scratch,
                                rounded);
                        if (need < bestExpansion) {
                            bestExpansion = need;
                        }
                    } else {
                        bestExpansion = 0.0D;
                    }
                }
            }
        }
        out.requiredExpansion = bestExpansion == Double.POSITIVE_INFINITY ? 0.0D : bestExpansion;
        out.reachExpansion = bestReachExpansion == Double.POSITIVE_INFINITY ? 0.0D : bestReachExpansion;
    }

    /**
     * True if every look the client may have picked with in this tick ({@link #evaluate}'s candidates, every trig
     * implementation) enters {@code target}'s box within {@code reachLimit} from every eye height, on every target
     * candidate: the tick's mouse-over then certainly had the target, unless a block or a nearer entity stood in front.
     * The opposite leniency of {@link #evaluate}: each box is shrunk by its candidate's radius and
     * {@link #NUMERIC_SLACK}, and the reach by the slack. The eye must be exact (no omitted position). No allocation.
     */
    public boolean certainlyPicked(double eyeBaseX, double eyeBaseY, double eyeBaseZ,
                                   boolean sneaking, boolean sneakUncertain,
                                   float prevYaw, float prevPitch, float curYaw, float curPitch,
                                   float tickYaw, float tickPitch, TrackedPlayer target, double reachLimit) {
        int candidates = target.branchCount();
        if (candidates == 0) {
            return false;
        }
        int eyeCount = eyes(sneaking, sneakUncertain);
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
        double reach = reachLimit - NUMERIC_SLACK;
        for (int c = 0; c < candidates; c++) {
            double inset = target.branchRadius(c) + NUMERIC_SLACK;
            if (inset >= target.halfWidth() + border) {
                return false;
            }
            target.certainBox(c, box).expand(border - inset);
            for (int e = 0; e < eyeCount; e++) {
                double ey = eyeBaseY + eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double d = Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ, lookX[l], lookY[l], lookZ[l],
                            box);
                    if (!(d <= reach)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Fills {@code out} with the distinct candidates first, second, third; returns how many. */
    private static int rotations(float first, float second, float third, float[] out) {
        out[0] = first;
        out[1] = second;
        int n = first == second ? 1 : 2;
        if (third != first && third != second) {
            out[n++] = third;
        }
        return n;
    }

    /**
     * Fills {@link #lookX}/{@link #lookY}/{@link #lookZ} with every distinct look vector the client may have aimed
     * with, each through every trig implementation in {@link #trigModes}: the rotations a client holds at mouse-over,
     * never a mix no client has. Pitch is live, so it is the current one with every yaw candidate: previous (vanilla
     * head yaw), current (mouse-delay fix) and the previous tick-ending one when a teleport answer replaced the
     * previous; plus the whole previous tick-ending rotation in that case. Entry 0 is the strict vanilla one
     * (previous yaw, current pitch, vanilla table). Returns how many.
     *
     * <p>From 1.11 the client picks with its current rotation (entry 0); 1.9-1.21.1 add the previous rotation whole,
     * which is the one an attack in a tick without a flying packet (no move, no turn) was aimed with.
     */
    private int looks(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw, float tickPitch) {
        // One attack asks for the same rotations up to four times (evaluate, the fresh view, the hit point, HitSelectA's
        // pick probe): the vectors of the last call are kept. Keyed by the bits, so -0.0 and 0.0 stay apart.
        int modes = trigModes;
        if (cachedLooks >= 0 && modes == lookModes
                && Float.floatToRawIntBits(prevYaw) == lookKey[0] && Float.floatToRawIntBits(prevPitch) == lookKey[1]
                && Float.floatToRawIntBits(curYaw) == lookKey[2] && Float.floatToRawIntBits(curPitch) == lookKey[3]
                && Float.floatToRawIntBits(tickYaw) == lookKey[4] && Float.floatToRawIntBits(tickPitch) == lookKey[5]) {
            return cachedLooks;
        }
        lookKey[0] = Float.floatToRawIntBits(prevYaw);
        lookKey[1] = Float.floatToRawIntBits(prevPitch);
        lookKey[2] = Float.floatToRawIntBits(curYaw);
        lookKey[3] = Float.floatToRawIntBits(curPitch);
        lookKey[4] = Float.floatToRawIntBits(tickYaw);
        lookKey[5] = Float.floatToRawIntBits(tickPitch);
        lookModes = modes;
        cachedLooks = computeLooks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch, modes);
        return cachedLooks;
    }

    private int computeLooks(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw,
                             float tickPitch, int modes) {
        if (!headYaw) {
            int n = addLooks(curYaw, curPitch, true, 1 << YAW_CURRENT, 0, modes);
            if (skipsTicks && !tickProven && (prevYaw != curYaw || prevPitch != curPitch)) {
                n = addLooks(prevYaw, prevPitch, false, (1 << YAW_SOURCES) - 1, n, modes);
            }
            return n;
        }
        int yawCount = rotations(prevYaw, curYaw, tickYaw, yaws);
        int n = 0;
        for (int y = 0; y < yawCount; y++) {
            float yaw = yaws[y];
            int sources = (yaw == prevYaw ? 1 << YAW_PREVIOUS : 0) | (yaw == curYaw ? 1 << YAW_CURRENT : 0);
            // The previous tick-ending yaw after a teleport answer is a one-off state, not a client trait: it stands
            // for every yaw source.
            if (yaw == tickYaw && tickYaw != prevYaw) {
                sources = (1 << YAW_SOURCES) - 1;
            }
            n = addLooks(yaws[y], curPitch, y == 0, sources, n, modes);
        }
        if (tickPitch != curPitch && (tickYaw != prevYaw || tickPitch != prevPitch)) {
            n = addLooks(tickYaw, tickPitch, false, (1 << YAW_SOURCES) - 1, n, modes);
        }
        if (skipsTicks && !tickProven && prevPitch != curPitch) {
            n = addLooks(prevYaw, prevPitch, false, (1 << YAW_SOURCES) - 1, n, modes);
        }
        return n;
    }

    /** Yaw a client aims with at mouse-over: the previous tick's (vanilla head yaw) or the current one (mouse-delay fix). */
    public static final int YAW_PREVIOUS = 0;
    public static final int YAW_CURRENT = 1;
    static final int YAW_SOURCES = 2;
    /** Number of interpretation bits in {@link AttackResult#reachInterpretations}. */
    public static final int INTERPRETATIONS = YAW_SOURCES * LookVector.TRIG_VARIANTS;

    /** Bit of an interpretation (yaw source and trig implementation), a fixed trait of one client. */
    public static int interpretation(int yawSource, int trig) {
        return yawSource * LookVector.TRIG_VARIANTS + trig;
    }

    private int addLooks(float yaw, float pitch, boolean strict, int sources, int n, int modes) {
        for (int m = 0; m < LookVector.TRIG_VARIANTS; m++) {
            if ((modes & (1 << m)) == 0 && !(strict && m == TRIG_VANILLA)) {
                continue;
            }
            LookVector.variant(lookFormula, m, yaw, pitch, look);
            int mask = 0;
            for (int s = 0; s < YAW_SOURCES; s++) {
                if ((sources & (1 << s)) != 0) {
                    mask |= 1 << interpretation(s, m);
                }
            }
            int seen = -1;
            for (int k = 0; k < n && seen < 0; k++) {
                if (lookX[k] == look.x && lookY[k] == look.y && lookZ[k] == look.z) {
                    seen = k;
                }
            }
            if (seen >= 0) {
                lookMask[seen] |= mask;
            } else {
                lookX[n] = look.x;
                lookY[n] = look.y;
                lookZ[n] = look.z;
                lookMask[n] = mask;
                n++;
            }
        }
        return n;
    }

    /**
     * The shortest legitimate ray entry distance (same eyes and rotations as {@link #evaluate}) to the boxes of the
     * given points (x, y, z, radius, see {@link TrackedPlayer#freshView}), each grown by the collision border, the
     * position slack, {@link #REACH_SLACK} and its radius. {@link Intersections#MISS} when no ray touches any.
     */
    public double rayDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      float prevYaw, float prevPitch, float curYaw, float curPitch,
                                      float tickYaw, float tickPitch, double[] points, int offset, int count) {
        return rayDistanceToPoints(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, prevYaw,
                prevPitch, curYaw, curPitch, tickYaw, tickPitch, points, offset, count, Aabb.PLAYER_HALF_WIDTH,
                Aabb.PLAYER_HEIGHT);
    }

    /** As above, for a target whose box has this half width and height (a mob's, {@code MobSizes}). */
    public double rayDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      float prevYaw, float prevPitch, float curYaw, float curPitch,
                                      float tickYaw, float tickPitch, double[] points, int offset, int count,
                                      double halfWidth, double height) {
        double expansion = border + omission(positionExact) + reachSlack;
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Intersections.MISS;
        for (int e = 0; e < eyeCount; e++) {
            double ey = eyeBaseY + eyeHeights[e];
            for (int l = 0; l < lookCount; l++) {
                for (int i = 0; i < count; i++) {
                    int o = offset + 4 * i;
                    box.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth, points[o] + halfWidth,
                            points[o + 1] + height, points[o + 2] + halfWidth).expand(expansion + points[o + 3]);
                    double d = Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ, lookX[l], lookY[l], lookZ[l],
                            box);
                    if (d < best) {
                        best = d;
                    }
                }
            }
        }
        return best;
    }

    /** Nearest point of the boxes of the given points from the sneak state's eye heights (as {@link #minPointDistance}). */
    public double pointDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                        boolean sneaking, boolean sneakUncertain, double[] points, int offset, int count) {
        return pointDistanceToPoints(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, points,
                offset, count, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT);
    }

    /** As above, for a target whose box has this half width and height. */
    public double pointDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                        boolean sneaking, boolean sneakUncertain, double[] points, int offset, int count,
                                        double halfWidth, double height) {
        double slack = omission(positionExact) + reachSlack;
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int o = offset + 4 * i;
            tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth, points[o] + halfWidth,
                    points[o + 1] + height, points[o + 2] + halfWidth).expand(points[o + 3] + border);
            for (int e = 0; e < eyeCount; e++) {
                best = Math.min(best,
                        Intersections.pointDistance(eyeBaseX, eyeBaseY + eyeHeights[e], eyeBaseZ, tight) - slack);
            }
        }
        return Math.max(0.0D, best);
    }
}
