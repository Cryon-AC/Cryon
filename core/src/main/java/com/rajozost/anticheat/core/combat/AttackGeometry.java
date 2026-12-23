package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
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
 * that may have moved by less than the omission and the previous tick's whole rotation as a further look, unless the
 * attack's span was certainly one tick ({@link #setSpan}).
 *
 * <p>The swimming eye explains almost any hit up to 1.22 blocks above or below the box, and every sprinting client may
 * swim as far as its packets tell; a 1.9+ client may also have a lower pose for want of room, which they do not tell
 * either. So {@link #evaluate} takes those eyes apart from the others: a hit only they explain keeps what the others
 * measured ({@link AttackResult#swimEye}), for the check that asks the world whether there was water or a low ceiling.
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
    private static final double MAX_EXPANSION = 3.0D;
    private static final double EXPANSION_PRECISION = 1.0e-4D;

    private final Aabb box = new Aabb();
    private final Aabb tight = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb rounded = new Aabb();
    // The 1.21.11+ item pick (itemDistance): the real box, the box grown by the margin, the hit point's clip.
    private final Aabb itemReal = new Aabb();
    private final Aabb itemBox = new Aabb();
    private final Aabb itemScratch = new Aabb();
    private final Vec3 look = new Vec3();
    private final float[] yaws = new float[3];
    /**
     * Every look {@link #looks} can add, per trig: three yaw candidates, the tick-ending and the 1.9-1.21.1 rotation; for
     * a 1.21.11+ client the current and the previous rotation and up to four item looks.
     */
    private static final int MAX_LOOKS = 6 * LookVector.TRIG_VARIANTS;
    private final double[] lookX = new double[MAX_LOOKS];
    private final double[] lookY = new double[MAX_LOOKS];
    private final double[] lookZ = new double[MAX_LOOKS];
    /** Per entry of {@link #lookX}: the interpretations ({@link #interpretation}) that produce that look vector. */
    private final int[] lookMask = new int[MAX_LOOKS];
    /** Per entry of {@link #lookX}: a 1.21.11+ item look ({@link #itemDistance}), not a plain ray. */
    private final boolean[] lookItem = new boolean[MAX_LOOKS];
    private double[] eyeHeights = new double[3];
    /** The most eye heights a client may have at once ({@link #eyeHeights(boolean, boolean, double[])}). */
    public static final int MAX_EYES = 3 * SyncedValue.MAX_VALUES;
    /** The scales a modern server's client may have ({@link #setScale}), or null: the vanilla 1. */
    private double[] scales;
    private int scaleCount;
    /** The rotations (float bits) and trig modes the look vectors were last computed for; -1 count: none. */
    private final int[] lookKey = new int[6];
    private int lookModes;
    private int cachedLooks = -1;
    /** The swimming pose's eye height (1.13+). */
    public static final double SWIM_EYE_HEIGHT = (double) 0.4F;
    /**
     * 1.21.11+ item pick ({@link Protocols#picksWithItemRange}): the margin of ViaVersion's {@code attack_range} component,
     * by which the pick grows a box ({@code hitboxMargin} 0.1F).
     */
    public static final double ITEM_BORDER = (double) 0.1F;
    /**
     * The farthest an item pick's hit point may be from the eye: {@code effectiveMaxRange + hitboxMargin}, summed as
     * floats ({@code AttackRange.isInRange}), 3.1F.
     */
    public static final double ITEM_LIMIT = (double) (3.0F + 0.1F);
    /** How much farther than the survival reach an item pick's hit point may be. */
    public static final double ITEM_MARGIN = ITEM_LIMIT - AttackResult.SURVIVAL_REACH;
    /**
     * The farthest an item pick's hit point lies from where the look enters the box grown by {@link #ITEM_BORDER}: at
     * most a quarter (0.1 of 0.4) of the way from there to the centre of a player's box, 1.15 from its corners.
     */
    public static final double ITEM_DEPTH = 0.3D;

    /**
     * How much nearer to the eye an item pick's hit point may be, along the unit look, than where the look enters the
     * box grown by {@link #ITEM_BORDER}: a quarter of the way to the centre of a player's box ({@link #ITEM_DEPTH}), of
     * which only the part back along the look counts.
     */
    public static double itemDepth(double lookX, double lookY, double lookZ) {
        return 0.25D * ((Aabb.PLAYER_HALF_WIDTH + ITEM_BORDER) * (Math.abs(lookX) + Math.abs(lookZ))
                + (0.5D * Aabb.PLAYER_HEIGHT + ITEM_BORDER) * Math.abs(lookY));
    }

    // Facts of the client's release (setVersion); the defaults are 1.8's.
    private double border = Aabb.COLLISION_BORDER;
    private double sneakEye = SelfState.EYE_HEIGHT_SNEAKING;
    private double omittedRadius = SelfState.OMITTED_POSITION_RADIUS;
    private int lookFormula = LookVector.FORMULA_LEGACY;
    private boolean headYaw = true;
    private boolean skipsTicks;
    private boolean swims;
    private boolean flyingShiftStands;
    private boolean itemPick;
    /** What an item pick grows a box by: {@link #ITEM_BORDER}, or a spear's ({@link #setSpear}). */
    private double itemBorder = ITEM_BORDER;
    private double spearExtra;
    // The attacker's pose facts for the next evaluation (setPose).
    private boolean swimPossible;
    /** 1.9+: without room for its box the client has a lower pose than its shift key says ({@link SwimPose}). */
    private boolean staysLow;
    /** The room that brings in the swimming eye: 1.13.x lies until its standing box fits, 1.14+ crouches as soon as it can. */
    private int lyingNeeds;
    private boolean forcedPossible;
    /** {@link #eyes} adds the poses the client's packets do not say ({@link #lowEyes}). */
    private int lowEyes = SwimPose.OWN;
    private boolean standPossible;
    /** The attack may belong to a tick without a flying packet ({@link #setSpan}, {@link #setHiddenTick}). */
    private boolean idleTicks;
    private boolean lookIdleTicks;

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
        idleTicks = skipsTicks;
        swims = Protocols.swims(protocol);
        staysLow = Protocols.newerThan18(protocol);
        lyingNeeds = protocol >= Protocols.V1_14 ? SwimPose.LYING : SwimPose.CROUCHED;
        flyingShiftStands = Protocols.flyingShiftStands(protocol);
        itemPick = Protocols.picksWithItemRange(protocol);
        cachedLooks = -1;
    }

    /**
     * After {@link #setVersion}: the server is not 1.8, so ViaVersion gives the items no attack range and the client
     * picks without them. An item that has one of its own is not modelled, but for a spear ({@link #setSpear}).
     */
    public void nativeItems() {
        itemPick = false;
        cachedLooks = -1;
    }

    /** What a spear grows a box by ({@code attack_range} of {@code Item.Properties.spear}, 1.21.11+). */
    private static final double SPEAR_BORDER = 0.125D;
    /** The most that brings the box's nearest point nearer: at a corner. */
    public static final double SPEAR_MARGIN = SPEAR_BORDER * Math.sqrt(3.0D);

    /**
     * For the next evaluations on a modern server: the client may have picked with a spear that left its hand before the
     * attack. {@code Minecraft.tick} runs the mouse-over before the hotbar keys, and {@code startAttack} checks its hit
     * point only against the range of the item now in the hand, which has none. The spear's ray goes {@code extra}
     * beyond the reach; 0: no spear.
     */
    public void setSpear(double extra) {
        boolean spear = extra > 0.0D;
        if (spear != spearExtra > 0.0D) {
            itemPick = spear;
            itemBorder = spear ? SPEAR_BORDER : ITEM_BORDER;
            cachedLooks = -1;
        }
        spearExtra = extra;
    }

    /** The scales the client may have now ({@code Attributes.SCALE}): its eye heights are multiplied by them. */
    public void setScale(SyncedValue scale) {
        if (scales == null) {
            scales = new double[SyncedValue.MAX_VALUES];
            eyeHeights = new double[MAX_EYES];
        }
        scaleCount = scale.values(scales);
    }

    /**
     * Pose facts for the evaluations that follow: {@code lowPossible} if the client may have the low pose's eye 0.4
     * (sprinting, a 1.13+ client may swim), {@code mayFly} if it may fly (a 1.14+ client then may stand while shift is
     * down).
     */
    public void setPose(boolean lowPossible, boolean mayFly) {
        swimPossible = swims && lowPossible;
        standPossible = flyingShiftStands && mayFly;
    }

    /**
     * Whether the world around the attacker is looked up for a hit only a lower pose explains ({@code SwimPose}): then a
     * 1.9+ client may also have had one for want of room.
     */
    public void setWorldKnown(boolean known) {
        forcedPossible = staysLow && known;
    }

    /** Whether the client may have had a lower pose than its packets say ({@link #setPose}, {@link #setWorldKnown}). */
    public boolean lowPossible() {
        return swimPossible || forcedPossible;
    }

    /**
     * The distances that follow are measured from the eyes of those poses too, down to {@code lowest} ({@link SwimPose}).
     */
    public void lowEyes(int lowest) {
        lowEyes = lowest;
    }

    /**
     * {@code oneTick}: the span between the last two flying packets was certainly one client tick, so its attacks were
     * made in the tick the last one ended: with that packet's rotation, from exactly where the one before left the client.
     * False (the default) for a client that skips idle ticks ({@link Protocols#skipsTicks}) while that is not known: an
     * attack may then belong to a tick without a flying packet, which was aimed with the previous rotation.
     */
    public void setSpan(boolean oneTick) {
        idleTicks = skipsTicks && !oneTick;
    }

    /**
     * After {@link #setSpan}, until the next one: a teleport answer in this span may have hidden the tick after it
     * ({@code PlayerContext.answersHideTicks}), which was aimed with that answer's rotation.
     */
    public void setHiddenTick() {
        idleTicks = true;
    }

    /** The release's pick border: 0.1 up to 1.8, 0 from 1.9. */
    public double border() {
        return border;
    }

    /** True for a 1.21.11+ client, which may pick with an item's attack range ({@link Protocols#picksWithItemRange}). */
    public boolean itemPick() {
        return itemPick;
    }

    /** How much an attack's nearest point may lie beyond the reach: {@link #ITEM_MARGIN} for an item pick, else 0. */
    private double attackMargin() {
        return spearExtra > 0.0D ? spearExtra + SPEAR_MARGIN : itemPick ? ITEM_MARGIN : 0.0D;
    }

    /**
     * Whether the eye is exactly the reported position: for a client that sends no packet for an idle tick
     * ({@link Protocols#skipsTicks}, {@link #setHiddenTick}) only on a span of one tick ({@link #setSpan}), as the eye may
     * otherwise have moved by less than the omission threshold since.
     */
    public boolean exact(boolean positionExact) {
        return positionExact && !idleTicks;
    }

    private double omission(boolean positionExact) {
        return exact(positionExact) ? 0.0D : omittedRadius;
    }

    /**
     * Fills {@link #eyeHeights} with the eye heights the client may have picked with: the one of its sneak state, both
     * while that state is uncertain or a 1.14+ client may fly, and the swimming one while it may swim; with
     * {@link #lowEyes} also those it has for want of room. Returns how many.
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
        boolean forced = lowEyes != SwimPose.OWN && forcedPossible;
        if (forced && n == 1 && !sneaking) {
            eyeHeights[n++] = sneakEye;
        }
        if (swimPossible || forced && swims && lowEyes >= lyingNeeds) {
            eyeHeights[n++] = SWIM_EYE_HEIGHT;
        }
        return scaleCount == 0 || scaleCount == 1 && scales[0] == 1.0D ? n : scaled(n);
    }

    /**
     * Every one of the {@code n} eye heights at every scale the client may have ({@code EntityDimensions.scale}): those of
     * one pose side by side ({@link #eyesPerPose}), the poses in their order.
     */
    private int scaled(int n) {
        for (int e = n - 1; e >= 0; e--) {
            float height = (float) eyeHeights[e];
            for (int s = 0; s < scaleCount; s++) {
                eyeHeights[e * scaleCount + s] = (double) (height * (float) scales[s]);
            }
        }
        return n * scaleCount;
    }

    /** How many of {@link #eyes} belong to each pose: one per scale. */
    private int eyesPerPose() {
        return Math.max(1, scaleCount);
    }

    private float leastScale() {
        float least = scaleCount == 0 ? 1.0F : (float) scales[0];
        for (int s = 1; s < scaleCount; s++) {
            least = Math.min(least, (float) scales[s]);
        }
        return least;
    }

    /** The eye heights the client may have now ({@link #setPose} first), into {@code out} ({@link #MAX_EYES} long); how many. */
    public int eyeHeights(boolean sneaking, boolean sneakUncertain, double[] out) {
        int n = eyes(sneaking, sneakUncertain);
        System.arraycopy(eyeHeights, 0, out, 0, n);
        return n;
    }

    /**
     * Rotation-free lower bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye
     * heights of its sneak state ({@link #evaluate}'s) and every target candidate, including the omission slack and
     * {@link #REACH_SLACK}. Usable when the attack arrives, before the rotation of its tick is known: no legitimate hit
     * can be farther than the reach limit plus this. An item pick's hit point may lie {@link #ITEM_MARGIN} beyond the
     * reach, so for a 1.21.11+ client this is that much less.
     */
    public double minPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                   boolean sneaking, boolean sneakUncertain, TrackedPlayer target) {
        return pointDistance(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, target,
                attackMargin());
    }

    /**
     * {@link #minPointDistance} for a right click on an entity: a 1.9+ client sends one only while the box is within its
     * entity reach ({@code isWithinEntityInteractionRange}, on the real box), whichever pick found it, so without the
     * item pick's margin.
     */
    public double interactPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                        boolean sneaking, boolean sneakUncertain, TrackedPlayer target) {
        return pointDistance(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, target, 0.0D);
    }

    private double pointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                 boolean sneaking, boolean sneakUncertain, TrackedPlayer target, double margin) {
        double slack = omission(positionExact) + REACH_SLACK + margin;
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
        double slack = omission(positionExact) + REACH_SLACK + attackMargin();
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
     * points) to the hitbox {@code minX..maxZ} grown by the pick border, less {@code slack}, {@link #REACH_SLACK} and an
     * item pick's margin ({@link #minPointDistance}): the gap between the two boxes on each axis. For eyes and targets
     * only known to lie in a box (a rider: its vehicle's tracked positions). No allocation.
     */
    public double boxPointDistance(double[] eye, double slack, double minX, double minY, double minZ, double maxX,
                                   double maxY, double maxZ) {
        double gx = Math.max(0.0D, Math.max(minX - border - eye[3], eye[0] - maxX - border));
        double gy = Math.max(0.0D, Math.max(minY - border - eye[4], eye[1] - maxY - border));
        double gz = Math.max(0.0D, Math.max(minZ - border - eye[5], eye[2] - maxZ - border));
        return Math.max(0.0D, Math.sqrt(gx * gx + gy * gy + gz * gz) - slack - REACH_SLACK - attackMargin());
    }

    /** The omission slack of the attacker's eye: 0 for an exact position, else the movement threshold. */
    public double omissionSlack(boolean positionExact) {
        return omission(positionExact);
    }

    /**
     * Smallest distance from the eye heights of the sneak state ({@link #evaluate}'s) to a right click's hit point
     * ({@code C02 INTERACT_AT}, relative to the target's position on the client) over every target candidate, less each
     * candidate's radius, the omission slack, {@link #REACH_SLACK} and {@link #HIT_POINT_SLACK}. The client's mouse-over
     * puts the hit point on its look ray at most the entity reach from the eye, so a legitimate value never exceeds it.
     * A hit point that is not a finite number (no client computes one) is infinitely far.
     */
    public double minHitPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      TrackedPlayer target, float hitX, float hitY, float hitZ) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return Double.POSITIVE_INFINITY;
        }
        double slack = omission(positionExact) + REACH_SLACK + HIT_POINT_SLACK;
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
     *
     * <p>An item look ({@link #lookItem}) that only entered the box grown by {@link #ITEM_BORDER} puts the hit point
     * where the line from that entry to the box's centre enters the real box ({@link #itemHitDistance}). The line runs
     * through the hit point, so the entry is known exactly and must lie on the ray instead.
     */
    public double hitPointRayResidual(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      float prevYaw, float prevPitch, float curYaw, float curPitch,
                                      float tickYaw, float tickPitch, TrackedPlayer target,
                                      float hitX, float hitY, float hitZ) {
        double slack = omission(positionExact) + REACH_SLACK + HIT_POINT_SLACK;
        int eyeCount = eyes(sneaking, sneakUncertain);
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
        // The item pick's entry into the grown box, for the two heights the client may show the target with.
        double tallest = target.height();
        double least = target.certainHeight();
        double kTall = itemPick ? itemEntryScale(hitX, hitY, hitZ, target.halfWidth(), tallest) : 0.0D;
        double kLeast = !itemPick ? 0.0D : least == tallest ? kTall
                : itemEntryScale(hitX, hitY, hitZ, target.halfWidth(), least);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double hx = target.branchX(c) + hitX - eyeBaseX;
            double hz = target.branchZ(c) + hitZ - eyeBaseZ;
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                double hy = target.branchY(c) + hitY - eyeBaseY - eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double off = offRay(hx, hy, hz, l);
                    if (lookItem[l]) {
                        // Entry = centre + (hit - centre) * k, so it lies (k - 1) * (hit - centre) before the hit point.
                        double k = kTall - 1.0D;
                        off = Math.min(off, offRay(hx + hitX * k, hy + (hitY - 0.5D * tallest) * k, hz + hitZ * k, l));
                        if (least != tallest) {
                            k = kLeast - 1.0D;
                            off = Math.min(off, offRay(hx + hitX * k, hy + (hitY - 0.5D * least) * k, hz + hitZ * k, l));
                        }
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

    /** Distance of a point (relative to the eye) from the ray along look {@code l}; from the eye if it lies behind it. */
    private double offRay(double x, double y, double z, int l) {
        double lx = lookX[l];
        double ly = lookY[l];
        double lz = lookZ[l];
        if (x * lx + y * ly + z * lz <= 0.0D) {
            return Math.sqrt(x * x + y * y + z * z);
        }
        // |h x l| / |l|: the look vector is unit only to float precision.
        double cx = y * lz - z * ly;
        double cy = z * lx - x * lz;
        double cz = x * ly - y * lx;
        return Math.sqrt((cx * cx + cy * cy + cz * cz) / (lx * lx + ly * ly + lz * lz));
    }

    /**
     * How many times farther from the box's centre than the hit point (relative to the target's position) the line
     * through both leaves the box grown by {@link #ITEM_BORDER}: where the item pick entered it. 1 for a hit point that
     * is not on the real box ({@link #HIT_POINT_SLACK}: the packet's float), which no margin hit gives.
     */
    private static double itemEntryScale(float hitX, float hitY, float hitZ, double halfWidth, double height) {
        double x = Math.abs(hitX);
        double y = Math.abs(hitY - 0.5D * height);
        double z = Math.abs(hitZ);
        double halfHeight = 0.5D * height;
        if (!(Math.abs(Math.max(Math.max(x, z) - halfWidth, y - halfHeight)) <= HIT_POINT_SLACK)) {
            return 1.0D;
        }
        // y / x: infinite for a hit point straight above, below or beside the centre, so that axis never bounds it.
        return Math.min((halfHeight + ITEM_BORDER) / y,
                Math.min((halfWidth + ITEM_BORDER) / x, (halfWidth + ITEM_BORDER) / z));
    }

    /**
     * HitboxD: how far a right click's hit point (relative to the target's position on the client) lies outside a
     * player's vanilla box ({@code half} and {@code height}: {@code TrackedPlayer.halfWidth} and {@code height}, the
     * crouching one for a 1.14+ viewer, scaled by a 1.20.5+ server's {@code scale} attribute) grown by the pick border
     * ({@link #border()}), the box {@code getMouseOver} intersects. The hit point is on that box's surface (the exit face
     * when the eye is inside it), or inside it when the client shows a smaller box (a dead or sleeping player), never
     * outside. Rounded to the float the packet carries, less {@link #HIT_POINT_SLACK}; never below 0;
     * infinite for a hit point that is not a finite number.
     */
    public static double hitPointOutsidePlayerBox(float hitX, float hitY, float hitZ, double border, double half,
                                                  double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return Double.POSITIVE_INFINITY;
        }
        double side = half + border;
        double out = Math.max(Math.abs(hitX) - side, Math.abs(hitZ) - side);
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
    public static boolean hitPointMadeUp(float hitX, float hitY, float hitZ, double border, double half,
                                         double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return true;
        }
        double out = hitPointOutsidePlayerBox(hitX, hitY, hitZ, border, half, height);
        if (out > 0.0D) {
            return out > MAX_MOVE;
        }
        return !onSurface(hitX, hitY, hitZ, half + border, -border, height + border)
                && !onSurface(hitX, hitY, hitZ, DEAD_HALF_WIDTH + border, -border, DEAD_HEIGHT + border);
    }

    /**
     * As {@link #hitPointMadeUp(float, float, float, double, double)} for a target whose pose and scale the server tells
     * ({@link TrackedPlayer#sized}): inside the box of those, only on its surface, and anywhere in the larger box while
     * the client may show either. {@code near}: {@link #eyeMayBeInMovedBox}.
     */
    public static boolean hitPointMadeUp(float hitX, float hitY, float hitZ, TrackedPlayer target, boolean near) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return true;
        }
        double half = target.halfWidth();
        double height = target.height();
        double out = Math.max(Math.max(Math.abs(hitX), Math.abs(hitZ)) - half, Math.max(hitY - height, -hitY));
        if (out > HIT_POINT_SLACK) {
            return out - HIT_POINT_SLACK > MAX_MOVE;
        }
        return !near && !target.sizeChanging() && !onSurface(hitX, hitY, hitZ, half, 0.0D, height);
    }

    /**
     * Whether the attacker stands close enough to some client view of the target that its eye may be inside the target's
     * box moved towards it by up to {@link #MAX_INSIDE_MOVE}: the client's ray then leaves that box through its far face,
     * which lies inside the vanilla box ({@link #hitPointMadeUp} cannot tell such a point from a made-up one).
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
        double out = hitPointOutsidePlayerBox(hitX, hitY, hitZ, border, target.halfWidth(), target.height());
        if (out <= 0.0D) {
            return 0.0D;
        }
        int eyeCount = eyes(sneaking, sneakUncertain);
        double omitted = omission(positionExact);
        double half = target.halfWidth() + border + HIT_POINT_SLACK;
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
    public static int outsideAxis(float hitX, float hitY, float hitZ, double border, double half, double height) {
        if (!(Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ))) {
            return -1;
        }
        double side = half + border;
        double x = Math.abs(hitX) - side;
        double y = Math.max(hitY - (height + border), -border - hitY);
        double z = Math.abs(hitZ) - side;
        return x >= y && x >= z ? 0 : y >= z ? 1 : 2;
    }

    /**
     * Fills the eye and pick facts of {@code out} ({@link AttackResult#eyeX} and on), for proofs about a pick from this
     * eye. Returns how many eye heights are possible.
     */
    public int eyeFacts(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact, boolean sneaking,
                        boolean sneakUncertain, AttackResult out) {
        int eyeCount = eyes(sneaking, sneakUncertain);
        out.eyeX = eyeBaseX;
        out.eyeY = eyeBaseY;
        out.eyeZ = eyeBaseZ;
        out.eyeSlack = omission(positionExact);
        // The swimming pose comes last, after one or two upright ones.
        int upright = swimPossible ? eyeCount - eyesPerPose() : eyeCount;
        out.eyeLow = eyeHeights[0];
        out.eyeHigh = eyeHeights[0];
        for (int e = 1; e < upright; e++) {
            out.eyeLow = Math.min(out.eyeLow, eyeHeights[e]);
            out.eyeHigh = Math.max(out.eyeHigh, eyeHeights[e]);
        }
        out.eyeLowUpright = out.eyeLow;
        for (int e = upright; e < eyeCount; e++) {
            out.eyeLow = Math.min(out.eyeLow, eyeHeights[e]);
        }
        // How low its pose can be where the world leaves no room, or in water.
        out.eyeLowest = swims || staysLow
                ? (double) ((float) (swims ? SWIM_EYE_HEIGHT : sneakEye) * leastScale()) : Double.NaN;
        out.maySwim = swimPossible;
        out.pickBorder = border;
        out.itemPick = itemPick;
        out.lookFormula = lookFormula;
        return eyeCount;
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
        evaluate(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, prevYaw, prevPitch, curYaw,
                curPitch, tickYaw, tickPitch, target, border, reachLimit, out);
    }

    /**
     * {@link #evaluate} for any pickable {@code target} with its own pick border ({@code Entity.getCollisionBorderSize}:
     * 1.0 for a fireball in every release).
     */
    public void evaluate(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                         boolean sneaking, boolean sneakUncertain,
                         float prevYaw, float prevPitch, float curYaw, float curPitch,
                         float tickYaw, float tickPitch, PickTarget target, double border, double reachLimit,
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

        int eyeCount = eyeFacts(eyeBaseX, eyeBaseY, eyeBaseZ, positionExact, sneaking, sneakUncertain, out);
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);

        out.targetCandidates = target.branchCount();
        bestExpansion = Double.POSITIVE_INFINITY;
        bestReachExpansion = Double.POSITIVE_INFINITY;
        // The lower poses' eyes come last in eyes(): only a hit the others do not explain asks for them.
        int perPose = eyesPerPose();
        int upright = swimPossible ? eyeCount - perPose : eyeCount;
        evaluateEyes(eyeBaseX, eyeBaseY, eyeBaseZ, 0, upright, lookCount, positionSlack, target, border, reachLimit,
                out);
        if (lowPossible() && out.minRayDistance > reachLimit) {
            out.keepUpright();
            lowEyes = SwimPose.LYING;
            eyeCount = eyes(sneaking, sneakUncertain);
            lowEyes = SwimPose.OWN;
            int crouched = swims && lyingNeeds == SwimPose.LYING ? eyeCount - perPose : eyeCount;
            if (crouched > upright) {
                evaluateEyes(eyeBaseX, eyeBaseY, eyeBaseZ, upright, crouched, lookCount, positionSlack, target, border,
                        reachLimit, out);
                out.keepCrouched();
            }
            evaluateEyes(eyeBaseX, eyeBaseY, eyeBaseZ, crouched, eyeCount, lookCount, positionSlack, target, border,
                    reachLimit, out);
            out.markSwimEye();
        }
    }

    // Accumulators of one evaluate(): infinite until some look asked for an expansion.
    private double bestExpansion;
    private double bestReachExpansion;

    /** Adds the eyes {@code fromEye} (inclusive) to {@code toEye} of {@link #eyeHeights} to {@code out}. */
    private void evaluateEyes(double eyeBaseX, double eyeBaseY, double eyeBaseZ, int fromEye, int toEye, int lookCount,
                              double positionSlack, PickTarget target, double border, double reachLimit,
                              AttackResult out) {
        double expansion = border + REACH_SLACK;
        double margin = attackMargin();
        for (int c = 0; c < out.targetCandidates; c++) {
            // A merged candidate stands for every position within its radius: grow the box by it.
            double branchRadius = target.branchRadius(c);
            target.branchBox(c, tight).expand(branchRadius);
            box.copyFrom(tight).expand(expansion);
            grown.copyFrom(tight).expand(border);
            boolean exactBox = branchRadius == 0.0D && positionSlack == 0.0D;

            for (int e = fromEye; e < toEye; e++) {
                double ex = eyeBaseX;
                double ey = eyeBaseY + eyeHeights[e];
                double ez = eyeBaseZ;

                // Distance to the box the ray tests (grown by the border), not the tight distance minus the border;
                // an item pick's hit point is on the real box, at most ITEM_MARGIN beyond reach.
                double point = Intersections.pointDistance(ex, ey, ez, grown) - positionSlack - margin;
                if (point < out.minPointDistance) {
                    out.minPointDistance = Math.max(0.0D, point);
                }

                for (int l = 0; l < lookCount; l++) {
                    double lx = lookX[l];
                    double ly = lookY[l];
                    double lz = lookZ[l];
                    boolean item = lookItem[l];
                    double d = item ? itemDistance(ex, ey, ez, lx, ly, lz, 0.0D, exactBox, positionSlack)
                            : Intersections.rayEntryDistanceRounded(ex, ey, ez, lx, ly, lz, box, positionSlack,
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
                        double need = item
                                ? itemExpansion(ex, ey, ez, lx, ly, lz, exactBox, positionSlack, reachLimit)
                                : Intersections.requiredExpansionRounded(ex, ey, ez, lx, ly, lz,
                                box, positionSlack, reachLimit, MAX_EXPANSION, EXPANSION_PRECISION, scratch, rounded);
                        if (need < bestReachExpansion) {
                            bestReachExpansion = need;
                        }
                    }
                    if (d == Intersections.MISS) {
                        if (bestExpansion == 0.0D) {
                            continue;
                        }
                        if (item) {
                            itemBox.copyFrom(tight).expand(itemBorder + REACH_SLACK);
                        }
                        double need = Intersections.requiredExpansionRounded(ex, ey, ez, lx, ly, lz,
                                item ? itemBox : box, positionSlack, Double.MAX_VALUE, MAX_EXPANSION,
                                EXPANSION_PRECISION, scratch, rounded);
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
     * An item look's distance ({@link #lookItem}): the distance from the eye to the hit point a 1.21.11+ client's item
     * pick puts on {@link #tight} grown by {@code grow}, less {@link #ITEM_MARGIN}, so that within the reach limit means
     * within {@link #ITEM_LIMIT}; {@link Intersections#MISS} when the look misses the box grown by {@link #ITEM_BORDER}
     * (the item pick finds nothing and the client falls back to the normal pick, the other looks). The client's own
     * hit point ({@link #itemHitDistance}) when the eye and the box are exact ({@code exact}), else the box's nearest
     * point less {@code slack}, which no hit point on it is nearer than. Never below 0. No allocation. For a spear
     * ({@link #setSpear}) how far the grown box is, less what its ray goes beyond the reach.
     */
    private double itemDistance(double ex, double ey, double ez, double lx, double ly, double lz, double grow,
                                boolean exact, double slack) {
        itemReal.copyFrom(tight).expand(grow);
        itemBox.copyFrom(itemReal).expand(itemBorder + REACH_SLACK);
        double entry = Intersections.rayEntryDistanceRounded(ex, ey, ez, lx, ly, lz, itemBox, slack, rounded);
        if (entry == Intersections.MISS || spearExtra > 0.0D) {
            return entry == Intersections.MISS ? entry : Math.max(0.0D, entry - spearExtra);
        }
        double d = exact ? itemHitDistance(ex, ey, ez, lx, ly, lz, itemReal, itemScratch) : Intersections.MISS;
        if (d == Intersections.MISS) {
            d = Intersections.pointDistance(ex, ey, ez, itemReal) - slack;
        }
        return Math.max(0.0D, d - REACH_SLACK - ITEM_MARGIN);
    }

    /**
     * {@link AttackResult#reachExpansion} of an item look: the smallest growth of {@link #tight} after which its
     * {@link #itemDistance} is within {@code limit}, by bisection to {@link #EXPANSION_PRECISION}.
     */
    private double itemExpansion(double ex, double ey, double ez, double lx, double ly, double lz, boolean exact,
                                 double slack, double limit) {
        if (itemDistance(ex, ey, ez, lx, ly, lz, 0.0D, exact, slack) <= limit) {
            return 0.0D;
        }
        if (!(itemDistance(ex, ey, ez, lx, ly, lz, MAX_EXPANSION, exact, slack) <= limit)) {
            return MAX_EXPANSION;
        }
        double lo = 0.0D;
        double hi = MAX_EXPANSION;
        while (hi - lo > EXPANSION_PRECISION) {
            double mid = 0.5D * (lo + hi);
            if (itemDistance(ex, ey, ez, lx, ly, lz, mid, exact, slack) <= limit) {
                hi = mid;
            } else {
                lo = mid;
            }
        }
        return hi;
    }

    /**
     * The distance from the eye to the hit point a 1.21.11+ client's item pick ({@code AttackRange.getClosesetHit},
     * {@code ProjectileUtil.getManyEntityHitResult}) puts on {@code real}, for a ray at least 3 long: the eye inside the
     * box is a hit at the eye; a ray that enters the box within its length hits it there; one that ends in the box grown
     * by {@link #ITEM_BORDER} hits where the line from its entry into that box to the box's centre enters the real box.
     * The ray's length, {@code 3 + max(0, getKnownMovement() . look)}, is not known here (the client's motion includes
     * knockback and pushes), so every length from 3 up is allowed: the nearer of the two hit points when either may be
     * the client's. The attack is sent if the result is within {@link #ITEM_LIMIT} ({@code Minecraft.startAttack}).
     * Blocks are not considered (a block only stops the pick). {@link Intersections#MISS} when the look misses the
     * grown box. {@code grown} is overwritten; no allocation.
     */
    public static double itemHitDistance(double ex, double ey, double ez, double lx, double ly, double lz, Aabb real,
                                         Aabb grown) {
        if (real.contains(ex, ey, ez)) {
            return 0.0D;
        }
        double onBox = Intersections.rayEntryDistance(ex, ey, ez, lx, ly, lz, real);
        if (onBox <= AttackResult.SURVIVAL_REACH) {
            // Every ray is at least this long: the exact hit.
            return onBox;
        }
        grown.copyFrom(real).expand(ITEM_BORDER);
        double entry = Intersections.rayEntryDistance(ex, ey, ez, lx, ly, lz, grown);
        if (entry == Intersections.MISS) {
            return Intersections.MISS;
        }
        // A ray ending between the two boxes: towards the centre from where it entered the grown one.
        double qx = ex + lx * entry;
        double qy = ey + ly * entry;
        double qz = ez + lz * entry;
        double dx = 0.5D * (real.minX + real.maxX) - qx;
        double dy = 0.5D * (real.minY + real.maxY) - qy;
        double dz = 0.5D * (real.minZ + real.maxZ) - qz;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length == 0.0D) {
            return Math.min(onBox, entry);
        }
        double s = Intersections.rayEntryDistance(qx, qy, qz, dx / length, dy / length, dz / length, real);
        if (s == Intersections.MISS) {
            return onBox;
        }
        double px = qx + dx / length * s - ex;
        double py = qy + dy / length * s - ey;
        double pz = qz + dz / length * s - ez;
        return Math.min(onBox, Math.sqrt(px * px + py * py + pz * pz));
    }

    /**
     * True if every look the client may have picked with in this tick ({@link #evaluate}'s candidates, every trig
     * implementation) enters {@code target}'s box within {@code reachLimit} from every eye height, on every target
     * candidate: the tick's mouse-over then certainly had the target, unless a block or a nearer entity stood in front.
     * The opposite leniency of {@link #evaluate}: each box is shrunk by its candidate's radius and
     * {@link #NUMERIC_SLACK}, and the reach by the slack. The eye must be exact (no omitted position). No allocation.
     *
     * <p>A 1.21.11+ client may hold an item or not: the normal looks must pick, and each item look must either hit the
     * box within reach (its attack is then sent) or certainly miss the box grown by {@link #ITEM_BORDER} (the normal
     * pick runs). Otherwise the item pick may have found the target beyond {@link #ITEM_LIMIT}, and the client only
     * swings.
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
            if (itemPick) {
                target.branchBox(c, itemBox).expand(target.branchRadius(c) + ITEM_BORDER + NUMERIC_SLACK);
            }
            for (int e = 0; e < eyeCount; e++) {
                double ey = eyeBaseY + eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double d = Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ, lookX[l], lookY[l], lookZ[l],
                            box);
                    if (!(d <= reach) && !(lookItem[l] && Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ,
                            lookX[l], lookY[l], lookZ[l], itemBox) == Intersections.MISS)) {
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
     * with, each through every trig implementation in {@link #ALL_TRIG}: the rotations a client holds at mouse-over,
     * never a mix no client has. Pitch is live, so it is the current one with every yaw candidate: previous (vanilla
     * head yaw), current (mouse-delay fix) and the previous tick-ending one when a teleport answer replaced the
     * previous; plus the whole previous tick-ending rotation in that case. Entry 0 is the strict vanilla one
     * (previous yaw, current pitch, vanilla table). Returns how many.
     *
     * <p>From 1.11 the client picks with its current rotation (entry 0); 1.9-1.21.1 add the previous rotation whole,
     * which is the one an attack in a tick without a flying packet (no move, no turn) was aimed with, unless the span
     * was certainly one tick ({@link #setSpan}). A 1.21.11+ client holding an item picks first with its attack range
     * ({@link Protocols#picksWithItemRange}): along {@code getHeadLookAngle()}, the yaw of the previous tick's
     * {@code aiStep} ({@code yHeadRot}) and the current pitch, the same candidates as the head yaw up to 1.10, added as
     * item looks ({@link #lookItem}).
     */
    private int looks(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw, float tickPitch) {
        // One attack asks for the same rotations up to four times (evaluate, the fresh view, the hit point, HitSelectA's
        // pick probe): the vectors of the last call are kept. Keyed by the bits, so -0.0 and 0.0 stay apart.
        int modes = ALL_TRIG;
        if (cachedLooks >= 0 && modes == lookModes && idleTicks == lookIdleTicks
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
        lookIdleTicks = idleTicks;
        cachedLooks = computeLooks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch, modes);
        return cachedLooks;
    }

    private int computeLooks(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw,
                             float tickPitch, int modes) {
        if (!headYaw) {
            int n = addLooks(curYaw, curPitch, true, 1 << YAW_CURRENT, 0, modes, false);
            if (idleTicks && (prevYaw != curYaw || prevPitch != curPitch)) {
                n = addLooks(prevYaw, prevPitch, false, (1 << YAW_SOURCES) - 1, n, modes, false);
            }
            if (itemPick) {
                n = headLooks(prevYaw, prevPitch, prevYaw, curPitch, tickYaw, tickPitch, n, modes, true);
            }
            return n;
        }
        return headLooks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch, 0, modes, false);
    }

    /**
     * The head-yaw looks from entry {@code n} on: the current pitch with the previous yaw, the current one (a mouse
     * delay fix; equal to the previous for an item look) and the previous tick-ending one after a teleport answer;
     * that tick-ending rotation whole; and for a client that skips idle ticks the previous rotation whole.
     */
    private int headLooks(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw, float tickPitch,
                          int n, int modes, boolean item) {
        int yawCount = rotations(prevYaw, curYaw, tickYaw, yaws);
        for (int y = 0; y < yawCount; y++) {
            float yaw = yaws[y];
            int sources = (yaw == prevYaw ? 1 << YAW_PREVIOUS : 0) | (yaw == curYaw ? 1 << YAW_CURRENT : 0);
            // The previous tick-ending yaw after a teleport answer is a one-off state, not a client trait: it stands
            // for every yaw source.
            if (yaw == tickYaw && tickYaw != prevYaw) {
                sources = (1 << YAW_SOURCES) - 1;
            }
            n = addLooks(yaws[y], curPitch, y == 0 && !item, sources, n, modes, item);
        }
        if (tickPitch != curPitch && (tickYaw != prevYaw || tickPitch != prevPitch)) {
            n = addLooks(tickYaw, tickPitch, false, (1 << YAW_SOURCES) - 1, n, modes, item);
        }
        if (idleTicks && prevPitch != curPitch) {
            n = addLooks(prevYaw, prevPitch, false, (1 << YAW_SOURCES) - 1, n, modes, item);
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

    private int addLooks(float yaw, float pitch, boolean strict, int sources, int n, int modes, boolean item) {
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
                if (lookX[k] == look.x && lookY[k] == look.y && lookZ[k] == look.z && lookItem[k] == item) {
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
                lookItem[n] = item;
                n++;
            }
        }
        return n;
    }

    /**
     * The shortest legitimate ray entry distance (same eyes and rotations as {@link #evaluate}) to the boxes of the
     * given points (x, y, z, radius, see {@link TrackedPlayer#freshView}), each grown by the collision border, the
     * position slack, {@link #REACH_SLACK} and its radius. {@link Intersections#MISS} when no ray touches any. An item
     * look ({@link #lookItem}) gives its {@link #itemDistance} instead.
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
        double slack = omission(positionExact);
        double expansion = border + slack + REACH_SLACK;
        int lookCount = looks(prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
        int eyeCount = eyes(sneaking, sneakUncertain);
        double best = Intersections.MISS;
        for (int e = 0; e < eyeCount; e++) {
            double ey = eyeBaseY + eyeHeights[e];
            for (int l = 0; l < lookCount; l++) {
                for (int i = 0; i < count; i++) {
                    int o = offset + 4 * i;
                    double d;
                    if (lookItem[l]) {
                        tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth,
                                points[o] + halfWidth, points[o + 1] + height, points[o + 2] + halfWidth)
                                .expand(points[o + 3]);
                        d = itemDistance(eyeBaseX, ey, eyeBaseZ, lookX[l], lookY[l], lookZ[l], 0.0D,
                                points[o + 3] == 0.0D && slack == 0.0D, slack);
                    } else {
                        box.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth,
                                points[o] + halfWidth, points[o + 1] + height, points[o + 2] + halfWidth)
                                .expand(expansion + points[o + 3]);
                        d = Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ, lookX[l], lookY[l], lookZ[l],
                                box);
                    }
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
        double slack = omission(positionExact) + REACH_SLACK + attackMargin();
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
