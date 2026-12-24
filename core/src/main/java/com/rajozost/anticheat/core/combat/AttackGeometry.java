package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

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
     * Reach/Hitbox slack. Every trig implementation is tried exactly ({@link PickLooks}), the eye, the target's
     * interpolated position and the box are the client's own doubles, so only the order of double operations in the ray
     * test differs from {@code AxisAlignedBB.calculateIntercept} (about 1e-15 at reach distance).
     * 1e-6 covers that with a wide margin; see docs/checks/reach-hitbox.md.
     */
    public static final double REACH_SLACK = 1.0e-6D;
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
    private final PickLooks looks = new PickLooks();
    private double[] eyeHeights = new double[3];
    /** The most eye heights a client may have at once ({@link #eyeHeights(boolean, boolean, double[])}). */
    public static final int MAX_EYES = 3 * SyncedValue.MAX_VALUES;
    /** The scales a modern server's client may have ({@link #setScale}), or null: the vanilla 1. */
    private double[] scales;
    private int scaleCount;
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

    /**
     * Uses the facts of the client's release ({@link Protocols}); 47 (1.8) and the 1.7 ones restore the defaults.
     * {@code tickEnd}: each tick ends with a flying packet ({@link Protocols#skipsTicks}).
     */
    public void setVersion(int protocol, boolean tickEnd) {
        border = Protocols.pickBorder(protocol);
        sneakEye = Protocols.sneakEyeHeight(protocol);
        omittedRadius = Protocols.movementThreshold(protocol);
        skipsTicks = Protocols.skipsTicks(protocol, tickEnd);
        idleTicks = skipsTicks;
        swims = Protocols.swims(protocol);
        staysLow = Protocols.newerThan18(protocol);
        lyingNeeds = protocol >= Protocols.V1_14 ? SwimPose.LYING : SwimPose.CROUCHED;
        flyingShiftStands = Protocols.flyingShiftStands(protocol);
        itemPick = Protocols.picksWithItemRange(protocol);
        looks.setVersion(protocol, itemPick);
    }

    /**
     * After {@link #setVersion}: the server is not 1.8, so ViaVersion gives the items no attack range and the client
     * picks without them. An item that has one of its own is not modelled, but for a spear ({@link #setSpear}).
     */
    public void nativeItems() {
        itemPick = false;
        looks.setItemPick(false);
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
            looks.setItemPick(spear);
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

    private int eyes(PickView view) {
        return eyes(view.sneaking, view.sneakUncertain);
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
    int eyeHeights(boolean sneaking, boolean sneakUncertain, double[] out) {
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
    public double minPointDistance(PickView view, TrackedPlayer target) {
        return pointDistance(view, target, attackMargin());
    }

    /**
     * {@link #minPointDistance} for a right click on an entity: a 1.9+ client sends one only while the box is within its
     * entity reach ({@code isWithinEntityInteractionRange}, on the real box), whichever pick found it, so without the
     * item pick's margin.
     */
    public double interactPointDistance(PickView view, TrackedPlayer target) {
        return pointDistance(view, target, 0.0D);
    }

    private double pointDistance(PickView view, TrackedPlayer target, double margin) {
        int eyeCount = eyes(view);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            // The border grows the box, not the distance: near an edge or corner the grown box is closer than
            // (distance to the tight box - border).
            target.branchBox(c, tight).expand(target.branchRadius(c) + border);
            best = Math.min(best, nearestEye(view, eyeCount));
        }
        return Math.max(0.0D, best - (omissionSlack(view.exact) + REACH_SLACK + margin));
    }

    /** Distance from the nearest of the first {@code eyeCount} eyes to {@link #tight}. */
    private double nearestEye(PickView view, int eyeCount) {
        double best = Double.POSITIVE_INFINITY;
        for (int e = 0; e < eyeCount; e++) {
            best = Math.min(best, Intersections.pointDistance(view.x, view.y + eyeHeights[e], view.z, tight));
        }
        return best;
    }

    /**
     * Rotation-free upper bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye heights
     * and every target candidate: at most the reach limit when the target was certainly within reach. A client that
     * skips idle ticks may stand up to the omission threshold off its last sent position.
     */
    public double maxPointDistance(PickView view, TrackedPlayer target) {
        int eyeCount = eyes(view);
        double most = 0.0D;
        for (int c = 0; c < target.branchCount(); c++) {
            target.certainBox(c, tight).expand(border);
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                most = Math.max(most,
                        Intersections.pointDistance(view.x, view.y + eyeHeights[e], view.z, tight) + radius);
            }
        }
        return skipsTicks ? most + omittedRadius : most;
    }

    /**
     * As {@link #minPointDistance} for a {@link TrackedPlayer#degraded} target, whose branches no longer hold every
     * position the client can show: the distance to {@link TrackedPlayer#hullBox} (grown by the border), which does.
     * NaN if the target is not degraded.
     */
    public double hullPointDistance(PickView view, TrackedPlayer target) {
        if (!target.hullBox(tight)) {
            return Double.NaN;
        }
        tight.expand(border);
        return Math.max(0.0D, nearestEye(view, eyes(view)) - (omissionSlack(view.exact) + REACH_SLACK + attackMargin()));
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
        return exact(positionExact) ? 0.0D : omittedRadius;
    }

    /**
     * Smallest distance from the eye heights of the sneak state ({@link #evaluate}'s) to a right click's hit point
     * ({@code C02 INTERACT_AT}, relative to the target's position on the client) over every target candidate, less each
     * candidate's radius, the omission slack, {@link #REACH_SLACK} and {@link HitPoints#SLACK}. The client's mouse-over
     * puts the hit point on its look ray at most the entity reach from the eye, so a legitimate value never exceeds it.
     * A hit point that is not a finite number (no client computes one) is infinitely far.
     */
    public double minHitPointDistance(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ) {
        if (!HitPoints.finite(hitX, hitY, hitZ)) {
            return Double.POSITIVE_INFINITY;
        }
        double slack = omissionSlack(view.exact) + REACH_SLACK + HitPoints.SLACK;
        int eyeCount = eyes(view);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double dx = target.branchX(c) + hitX - view.x;
            double dz = target.branchZ(c) + hitZ - view.z;
            double py = target.branchY(c) + hitY - view.y;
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
     * omission slack and {@link HitPoints#SLACK}; never below 0. {@code getMouseOver} puts the hit point on the ray
     * from the eye ({@code calculateIntercept} of the segment eye to eye + look x block reach), so for a legitimate
     * client branch position + hit point lies on one of these rays (in front of the eye). A shown target moved by
     * {@code d} is off by the part of {@code d} across the ray.
     *
     * <p>An item look ({@link PickLooks#item}) that only entered the box grown by {@link #ITEM_BORDER} puts the hit point
     * where the line from that entry to the box's centre enters the real box ({@link #itemHitDistance}). The line runs
     * through the hit point, so the entry is known exactly and must lie on the ray instead.
     */
    public double hitPointRayResidual(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ) {
        double slack = omissionSlack(view.exact) + REACH_SLACK + HitPoints.SLACK;
        int eyeCount = eyes(view);
        int lookCount = looks.of(view, idleTicks);
        // The item pick's entry into the grown box, for the two heights the client may show the target with.
        double tallest = target.height();
        double least = target.certainHeight();
        double kTall = itemPick ? itemEntryScale(hitX, hitY, hitZ, target.halfWidth(), tallest) : 0.0D;
        double kLeast = !itemPick ? 0.0D : least == tallest ? kTall
                : itemEntryScale(hitX, hitY, hitZ, target.halfWidth(), least);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double hx = target.branchX(c) + hitX - view.x;
            double hz = target.branchZ(c) + hitZ - view.z;
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                double hy = target.branchY(c) + hitY - view.y - eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double off = offRay(hx, hy, hz, l);
                    if (looks.item[l]) {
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
        double lx = looks.x[l];
        double ly = looks.y[l];
        double lz = looks.z[l];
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
     * is not on the real box ({@link HitPoints#SLACK}: the packet's float), which no margin hit gives.
     */
    private static double itemEntryScale(float hitX, float hitY, float hitZ, double halfWidth, double height) {
        double x = Math.abs(hitX);
        double y = Math.abs(hitY - 0.5D * height);
        double z = Math.abs(hitZ);
        double halfHeight = 0.5D * height;
        if (!(Math.abs(Math.max(Math.max(x, z) - halfWidth, y - halfHeight)) <= HitPoints.SLACK)) {
            return 1.0D;
        }
        // y / x: infinite for a hit point straight above, below or beside the centre, so that axis never bounds it.
        return Math.min((halfHeight + ITEM_BORDER) / y,
                Math.min((halfWidth + ITEM_BORDER) / x, (halfWidth + ITEM_BORDER) / z));
    }

    /**
     * Reach by a moved box, for a right click's hit point outside the vanilla box ({@link HitPoints#outside}):
     * how far the client's box can have been moved towards the attacker for the hit point (relative to the target's
     * position on the client, which such a client keeps) to lie on it, over every client view of the target and both eye
     * heights when the sneak state is uncertain. Towards the attacker is one of two lines: horizontally from the target
     * towards the attacker (as Misplace moves the whole target), or back along the ray from the eye through the hit point
     * (the box shown closer along the look). Either may be off by {@link HitPoints#MOVE_DIRECTION_SLACK} plus the view's own
     * uncertainty per block moved ({@link HitPoints#movedEntry}). A Reach module that moves the box (Drip Lite) leaves every hit
     * point on such a move; a grown box (Hitboxes) also puts points above, below or behind the vanilla box, where none
     * reaches. Returns the move (0 for a point on the vanilla box), {@link Double#POSITIVE_INFINITY} when no move explains
     * the point or the move is over {@link HitPoints#MAX_MOVE}.
     */
    public double hitPointMovedBox(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ) {
        if (!HitPoints.finite(hitX, hitY, hitZ)) {
            return Double.POSITIVE_INFINITY;
        }
        double out = HitPoints.outside(hitX, hitY, hitZ, border, target.halfWidth(), target.height());
        if (out <= 0.0D) {
            return 0.0D;
        }
        int eyeCount = eyes(view);
        double omitted = omissionSlack(view.exact);
        double half = target.halfWidth() + border + HitPoints.SLACK;
        double bottom = -border - HitPoints.SLACK;
        double top = target.height() + border + HitPoints.SLACK;
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double ax = view.x - target.branchX(c);
            double az = view.z - target.branchZ(c);
            double flat = Math.sqrt(ax * ax + az * az);
            double angle = HitPoints.MOVE_DIRECTION_SLACK + (target.branchRadius(c) + omitted) / Math.max(1.0D, flat);
            if (flat > 1.0e-6D) {
                // Horizontally away from the attacker: the box moved towards it.
                best = Math.min(best, HitPoints.movedEntry(hitX, hitY, hitZ, -ax / flat, 0.0D, -az / flat, angle, 0.0D,
                        half, bottom, top));
            }
            for (int e = 0; e < eyeCount; e++) {
                // On along the ray from the eye through the hit point: the box shown closer along the look.
                double rx = hitX - ax;
                double ry = hitY - (view.y + eyeHeights[e] - target.branchY(c));
                double rz = hitZ - az;
                double length = Math.sqrt(rx * rx + ry * ry + rz * rz);
                if (length > 1.0e-6D) {
                    best = Math.min(best, HitPoints.movedEntry(hitX, hitY, hitZ, rx / length, ry / length, rz / length, angle,
                            angle, half, bottom, top));
                }
            }
        }
        return best > HitPoints.MAX_MOVE ? Double.POSITIVE_INFINITY : best;
    }

    /**
     * Fills the eye and pick facts of {@code out} ({@link AttackResult#eyeX} and on), for proofs about a pick from this
     * eye. Returns how many eye heights are possible.
     */
    public int eyeFacts(PickView view, AttackResult out) {
        int eyeCount = eyes(view);
        out.eyeX = view.x;
        out.eyeY = view.y;
        out.eyeZ = view.z;
        out.eyeSlack = omissionSlack(view.exact);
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
        out.lookFormula = looks.formula();
        return eyeCount;
    }

    /**
     * Fills {@code out} for an attack on {@code target}
     * {@code reachLimit}: the client's entity reach (3.0, 6.0 while it may
     * be in creative).
     */
    public void evaluate(PickView view, TrackedPlayer target, double reachLimit, AttackResult out) {
        evaluate(view, target, border, reachLimit, out);
    }

    /**
     * {@link #evaluate} for any pickable {@code target} with its own pick border ({@code Entity.getCollisionBorderSize}:
     * 1.0 for a fireball in every release).
     */
    public void evaluate(PickView view, PickTarget target, double border, double reachLimit,
                         AttackResult out) {
        out.reset();
        out.reachLimit = reachLimit;
        out.attackerPositionApproximate = !exact(view.exact);
        out.lowResolution = target.lowResolution();
        out.prevYaw = view.prevYaw;
        out.prevPitch = view.prevPitch;
        out.curYaw = view.curYaw;
        out.curPitch = view.curPitch;
        out.tickYaw = view.tickYaw;
        out.tickPitch = view.tickPitch;

        // An omitted position puts the eye anywhere within the radius of the reported one: a ball, so the rays are
        // tested against the box grown by that ball (Intersections.rayEntryDistanceRounded), not by a cube.
        double positionSlack = omissionSlack(view.exact);

        int eyeCount = eyeFacts(view, out);
        int lookCount = looks.of(view, idleTicks);

        out.targetCandidates = target.branchCount();
        bestExpansion = Double.POSITIVE_INFINITY;
        bestReachExpansion = Double.POSITIVE_INFINITY;
        // The lower poses' eyes come last in eyes(): only a hit the others do not explain asks for them.
        int perPose = eyesPerPose();
        int upright = swimPossible ? eyeCount - perPose : eyeCount;
        evaluateEyes(view, 0, upright, lookCount, positionSlack, target, border, reachLimit,
                out);
        if (lowPossible() && out.minRayDistance > reachLimit) {
            out.keepUpright();
            lowEyes = SwimPose.LYING;
            eyeCount = eyes(view);
            lowEyes = SwimPose.OWN;
            int crouched = swims && lyingNeeds == SwimPose.LYING ? eyeCount - perPose : eyeCount;
            if (crouched > upright) {
                evaluateEyes(view, upright, crouched, lookCount, positionSlack, target, border,
                        reachLimit, out);
                out.keepCrouched();
            }
            evaluateEyes(view, crouched, eyeCount, lookCount, positionSlack, target, border,
                    reachLimit, out);
            out.markSwimEye();
        }
    }

    // Accumulators of one evaluate(): infinite until some look asked for an expansion.
    private double bestExpansion;
    private double bestReachExpansion;

    /** Adds the eyes {@code fromEye} (inclusive) to {@code toEye} of {@link #eyeHeights} to {@code out}. */
    private void evaluateEyes(PickView view, int fromEye, int toEye, int lookCount,
                              double positionSlack, PickTarget target, double border, double reachLimit, AttackResult out) {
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
                double ex = view.x;
                double ey = view.y + eyeHeights[e];
                double ez = view.z;

                // Distance to the box the ray tests (grown by the border), not the tight distance minus the border;
                // an item pick's hit point is on the real box, at most ITEM_MARGIN beyond reach.
                double point = Intersections.pointDistance(ex, ey, ez, grown) - positionSlack - margin;
                if (point < out.minPointDistance) {
                    out.minPointDistance = Math.max(0.0D, point);
                }

                for (int l = 0; l < lookCount; l++) {
                    double lx = looks.x[l];
                    double ly = looks.y[l];
                    double lz = looks.z[l];
                    boolean item = looks.item[l];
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
                        for (int mask = looks.mask[l]; mask != 0; mask &= mask - 1) {
                            int bit = Integer.numberOfTrailingZeros(mask);
                            if (d < out.interpretationRayDistance[bit]) {
                                out.interpretationRayDistance[bit] = d;
                            }
                        }
                    }
                    if (d <= reachLimit) {
                        out.reachInterpretations |= looks.mask[l];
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
     * An item look's distance ({@link PickLooks#item}): the distance from the eye to the hit point a 1.21.11+ client's item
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
    public boolean certainlyPicked(PickView view, TrackedPlayer target, double reachLimit) {
        int candidates = target.branchCount();
        if (candidates == 0) {
            return false;
        }
        int eyeCount = eyes(view);
        int lookCount = looks.of(view, idleTicks);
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
                double ey = view.y + eyeHeights[e];
                for (int l = 0; l < lookCount; l++) {
                    double d = Intersections.rayEntryDistance(view.x, ey, view.z, looks.x[l], looks.y[l], looks.z[l],
                            box);
                    if (!(d <= reach) && !(looks.item[l] && Intersections.rayEntryDistance(view.x, ey, view.z,
                            looks.x[l], looks.y[l], looks.z[l], itemBox) == Intersections.MISS)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** As above, for a target whose box has this half width and height (a mob's, {@code MobSizes}). */
    public double rayDistanceToPoints(PickView view, double[] points, int offset, int count,
                                      double halfWidth, double height) {
        double slack = omissionSlack(view.exact);
        double expansion = border + slack + REACH_SLACK;
        int lookCount = looks.of(view, idleTicks);
        int eyeCount = eyes(view);
        double best = Intersections.MISS;
        for (int e = 0; e < eyeCount; e++) {
            double ey = view.y + eyeHeights[e];
            for (int l = 0; l < lookCount; l++) {
                for (int i = 0; i < count; i++) {
                    int o = offset + 4 * i;
                    double d;
                    if (looks.item[l]) {
                        tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth,
                                points[o] + halfWidth, points[o + 1] + height, points[o + 2] + halfWidth)
                                .expand(points[o + 3]);
                        d = itemDistance(view.x, ey, view.z, looks.x[l], looks.y[l], looks.z[l], 0.0D,
                                points[o + 3] == 0.0D && slack == 0.0D, slack);
                    } else {
                        box.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth,
                                points[o] + halfWidth, points[o + 1] + height, points[o + 2] + halfWidth)
                                .expand(expansion + points[o + 3]);
                        d = Intersections.rayEntryDistance(view.x, ey, view.z, looks.x[l], looks.y[l], looks.z[l],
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

    /** As above, for a target whose box has this half width and height. */
    public double pointDistanceToPoints(PickView view, double[] points, int offset, int count,
                                        double halfWidth, double height) {
        int eyeCount = eyes(view);
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int o = offset + 4 * i;
            tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth, points[o] + halfWidth,
                    points[o + 1] + height, points[o + 2] + halfWidth).expand(points[o + 3] + border);
            best = Math.min(best, nearestEye(view, eyeCount));
        }
        return Math.max(0.0D, best - (omissionSlack(view.exact) + REACH_SLACK + attackMargin()));
    }
}
