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
     * Whether the eye is exactly the reported position: never for a client that sends no packet for an idle tick
     * ({@link Protocols#skipsTicks}), so the eye may have moved by less than the omission threshold since.
     */
    public boolean exact(boolean positionExact) {
        return positionExact && !skipsTicks;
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
            target.branchBox(c, box).expand(border - inset);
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
            if (skipsTicks && (prevYaw != curYaw || prevPitch != curPitch)) {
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
        if (skipsTicks && prevPitch != curPitch) {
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
