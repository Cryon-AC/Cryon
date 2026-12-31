package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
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
 * <h2>Newer clients (ViaVersion)</h2> {@link #setVersion} switches these facts to the client's release
 * (docs/CLIENT-1.9.md): no border from 1.9, the crouching eye 1.27 from 1.14 and the swimming eye 0.4 from 1.13 ({@link
 * EyeHeights#setPose}), the current rotation only from 1.11, the 1.13+ look formula, the 2.0E-4 omission from 1.18.2,
 * and for 1.9-1.21.1, which skip idle ticks, an eye that may have moved by less than the omission and the previous
 * tick's whole rotation as a further look, unless the attack's span was certainly one tick ({@link #setSpan}).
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
     * test differs from {@code AxisAlignedBB.calculateIntercept} (about 1e-15 at reach distance), and up to 1.2e-7
     * where the client rounds the distance to a float ({@code Vec3.distanceTo}) or lets the ray pass 1e-7 beside the
     * box (1.13+). 1e-6 covers that with a wide margin; see docs/checks/reach-hitbox.md.
     */
    public static final double REACH_SLACK = 1.0e-6D;
    private static final double MAX_EXPANSION = 3.0D;
    private static final double EXPANSION_PRECISION = 1.0e-4D;

    private final Aabb box = new Aabb();
    private final Aabb tight = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb rounded = new Aabb();
    private final PickLooks looks = new PickLooks();
    private final EyeHeights eyes = new EyeHeights();
    private final ItemPick item = new ItemPick();
    private final HitPointGeometry hitPoints = new HitPointGeometry(this, eyes, looks);
    // Facts of the client's release (setVersion); the defaults are 1.8's.
    private double border = Aabb.COLLISION_BORDER;
    private double omittedRadius = SelfState.OMITTED_POSITION_RADIUS;
    private boolean skipsTicks;
    private boolean nativeItems;
    /** The attack may belong to a tick without a flying packet ({@link #setSpan}, {@link #setHiddenTick}). */
    private boolean idleTicks;
    /** {@link #setPush}. */
    private double push;

    /**
     * Uses the facts of the client's release ({@link Protocols}); 47 (1.8) and the 1.7 ones restore the defaults.
     * {@code tickEnd}: each tick ends with a flying packet ({@link Protocols#skipsTicks}).
     */
    public void setVersion(int protocol, boolean tickEnd) {
        border = Protocols.pickBorder(protocol);
        eyes.setVersion(protocol);
        omittedRadius = Protocols.movementThreshold(protocol);
        skipsTicks = Protocols.skipsTicks(protocol, tickEnd);
        idleTicks = skipsTicks;
        item.setActive(Protocols.picksWithItemRange(protocol));
        looks.setVersion(protocol, item.active());
    }

    /**
     * After {@link #setVersion}: the server is not 1.8, so ViaVersion gives the items no attack range and the client
     * picks without them. An item that has one of its own is not modelled, but for a spear ({@link #setSpear}).
     */
    public void nativeItems() {
        nativeItems = true;
        eyes.keepsPose();
        item.setActive(false);
        looks.setItemPick(false);
    }

    /**
     * For the next evaluations on a modern server: the client may have picked with a spear that left its hand before
     * the attack. {@code Minecraft.tick} runs the mouse-over before the hotbar keys, and {@code startAttack} checks its
     * hit point only against the range of the item now in the hand, which has none. The spear's ray goes {@code extra}
     * beyond the reach; 0: no spear.
     */
    public void setSpear(double extra) {
        if (item.setSpear(extra)) {
            looks.setItemPick(item.active());
        }
    }

    /**
     * {@code oneTick}: the span between the last two flying packets was certainly one client tick, so its attacks were
     * made in the tick the last one ended: with that packet's rotation, from exactly where the one before left the
     * client. False (the default) for a client that skips idle ticks ({@link Protocols#skipsTicks}) while that is not
     * known: an attack may then belong to a tick without a flying packet, which was aimed with the previous rotation.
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

    /**
     * For the next evaluations: the client may show itself or the target this much off, as a piston moves both after the
     * tick has sent its position. 0: no piston.
     */
    public void setPush(double push) {
        this.push = push;
    }

    /** The eye heights the client may have now. */
    public EyeHeights eyes() {
        return eyes;
    }

    /** What a right click's hit point says, with this client's eyes and looks. */
    public HitPointGeometry hitPoints() {
        return hitPoints;
    }

    /** Fills {@link #looks} with every look the client may have picked with; how many. */
    int looks(PickView view) {
        return looks.of(view, idleTicks);
    }

    /** The release's pick border: 0.1 up to 1.8, 0 from 1.9. */
    public double border() {
        return border;
    }

    /**
     * True for a 1.21.11+ client, which may pick with an item's attack range ({@link Protocols#picksWithItemRange}).
     */
    public boolean itemPick() {
        return item.active();
    }

    /** What that pick grows the boxes by. */
    double itemMargin() {
        return item.border();
    }

    /**
     * Whether the eye is exactly the reported position: for a client that sends no packet for an idle tick ({@link
     * Protocols#skipsTicks}, {@link #setHiddenTick}) only on a span of one tick ({@link #setSpan}), as the eye may
     * otherwise have moved by less than the omission threshold since.
     */
    public boolean exact(boolean positionExact) {
        return positionExact && !idleTicks;
    }

    /**
     * Rotation-free lower bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye
     * heights of its sneak state ({@link #evaluate}'s) and every target candidate, including the omission slack and
     * {@link #REACH_SLACK}. Usable when the attack arrives, before the rotation of its tick is known: no legitimate hit
     * can be farther than the reach limit plus this. An item pick's hit point may lie {@link ItemPick#MARGIN} beyond
     * the reach, so for a 1.21.11+ client this is that much less.
     */
    public double minPointDistance(PickView view, TrackedPlayer target) {
        return pointDistance(view, target, item.margin());
    }

    /**
     * {@link #minPointDistance} for a right click on an entity: a 1.9+ client sends one only while the box is within
     * its entity reach ({@code isWithinEntityInteractionRange}, on the real box), whichever pick found it, so without
     * the item pick's margin.
     */
    public double interactPointDistance(PickView view, TrackedPlayer target) {
        return pointDistance(view, target, 0.0D);
    }

    private double pointDistance(PickView view, TrackedPlayer target, double margin) {
        int eyeCount = eyes.of(view);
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
            best = Math.min(best, Intersections.pointDistance(view.x, view.y + eyes.heights[e], view.z, tight));
        }
        return best;
    }

    /**
     * Rotation-free upper bound on the distance from the attacker's eye to {@code target}'s hitbox, over the eye
     * heights and every target candidate: at most the reach limit when the target was certainly within reach. A client
     * that skips idle ticks may stand up to the omission threshold off its last sent position.
     */
    public double maxPointDistance(PickView view, TrackedPlayer target) {
        int eyeCount = eyes.of(view);
        double most = 0.0D;
        for (int c = 0; c < target.branchCount(); c++) {
            target.certainBox(c, tight).expand(border);
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                most = Math.max(most,
                        Intersections.pointDistance(view.x, view.y + eyes.heights[e], view.z, tight) + radius);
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
        double slack = omissionSlack(view.exact) + REACH_SLACK + item.margin();
        return Math.max(0.0D, nearestEye(view, eyes.of(view)) - slack);
    }

    /**
     * Rotation-free lower bound on the distance from any eye in the box {@code eye} (min x, y, z, max x, y, z of eye
     * points) to the hitbox {@code minX..maxZ} grown by the pick border, less {@code slack}, {@link #REACH_SLACK} and
     * an item pick's margin ({@link #minPointDistance}): the gap between the two boxes on each axis. For eyes and
     * targets only known to lie in a box (a rider: its vehicle's tracked positions). No allocation.
     */
    public double boxPointDistance(double[] eye, double slack, double minX, double minY, double minZ, double maxX,
                                   double maxY, double maxZ) {
        double gx = Math.max(0.0D, Math.max(minX - border - eye[3], eye[0] - maxX - border));
        double gy = Math.max(0.0D, Math.max(minY - border - eye[4], eye[1] - maxY - border));
        double gz = Math.max(0.0D, Math.max(minZ - border - eye[5], eye[2] - maxZ - border));
        return Math.max(0.0D, Math.sqrt(gx * gx + gy * gy + gz * gz) - slack - REACH_SLACK - item.margin());
    }

    /**
     * The omission slack of the attacker's eye: 0 for an exact position, else the movement threshold; and what a piston
     * may have moved it by ({@link #setPush}).
     */
    public double omissionSlack(boolean positionExact) {
        return (exact(positionExact) ? 0.0D : omittedRadius) + push;
    }

    /**
     * Fills the eye, look and pick facts of {@code out} ({@link AttackResult#eyeX} and on), for proofs about a pick from this
     * eye. Returns how many eye heights are possible.
     */
    public int eyeFacts(PickView view, AttackResult out) {
        int eyeCount = eyes.of(view);
        out.eyeX = view.x;
        out.eyeY = view.y;
        out.eyeZ = view.z;
        out.eyeSlack = omissionSlack(view.exact);
        eyes.facts(eyeCount, out);
        out.pickBorder = border;
        out.itemPick = item.active();
        out.oneLook = nativeItems && !idleTicks && looks.current();
        out.lookFormula = looks.formula();
        out.prevYaw = view.prevYaw;
        out.prevPitch = view.prevPitch;
        out.curYaw = view.curYaw;
        out.curPitch = view.curPitch;
        out.tickYaw = view.tickYaw;
        out.tickPitch = view.tickPitch;
        return eyeCount;
    }

    /**
     * Fills {@code out} for an attack on {@code target}; {@code reachLimit}: the client's entity reach (3.0, or 6.0
     * while it may be in creative).
     */
    public void evaluate(PickView view, TrackedPlayer target, double reachLimit, AttackResult out) {
        evaluate(view, target, border, reachLimit, out);
    }

    /**
     * {@link #evaluate} for any pickable {@code target} with its own pick border ({@code
     * Entity.getCollisionBorderSize}: 1.0 for a fireball in every release).
     */
    public void evaluate(PickView view, PickTarget target, double border, double reachLimit,
                         AttackResult out) {
        out.reset();
        out.reachLimit = reachLimit;
        out.attackerPositionApproximate = !exact(view.exact);
        out.lowResolution = target.lowResolution();

        // An omitted position puts the eye anywhere within the radius of the reported one: a ball, so the rays are
        // tested against the box grown by that ball (Intersections.rayEntryDistanceRounded), not by a cube.
        double positionSlack = omissionSlack(view.exact);

        int eyeCount = eyeFacts(view, out);
        int lookCount = looks(view);

        out.targetCandidates = target.branchCount();
        bestExpansion = Double.POSITIVE_INFINITY;
        bestReachExpansion = Double.POSITIVE_INFINITY;
        // The lower poses' eyes come last: only a hit the others do not explain asks for them.
        int upright = eyes.upright(eyeCount);
        evaluateEyes(view, 0, upright, lookCount, positionSlack, target, border, reachLimit,
                out);
        if (eyes.lowPossible() && out.minRayDistance > reachLimit) {
            out.keepUpright();
            eyeCount = eyes.withLow(view);
            int crouched = eyes.crouched(eyeCount);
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

    /** Adds the eyes {@code fromEye} (inclusive) to {@code toEye} of {@link EyeHeights#heights} to {@code out}. */
    private void evaluateEyes(PickView view, int fromEye, int toEye, int lookCount, double positionSlack,
                              PickTarget target, double border, double reachLimit, AttackResult out) {
        double expansion = border + REACH_SLACK;
        double margin = item.margin();
        for (int c = 0; c < out.targetCandidates; c++) {
            // A merged candidate stands for every position within its radius: grow the box by it.
            double branchRadius = target.branchRadius(c);
            target.branchBox(c, tight).expand(branchRadius);
            box.copyFrom(tight).expand(expansion);
            boolean exactBox = branchRadius == 0.0D && positionSlack == 0.0D;

            for (int e = fromEye; e < toEye; e++) {
                double ex = view.x;
                double ey = view.y + eyes.heights[e];
                double ez = view.z;

                // Distance to the box the ray tests (grown by the border and the slack), not the tight distance minus
                // the border; an item pick's hit point is on the real box, at most MARGIN beyond reach.
                double point = Intersections.pointDistance(ex, ey, ez, box) - positionSlack - margin;
                if (point < out.minPointDistance) {
                    out.minPointDistance = Math.max(0.0D, point);
                }

                for (int l = 0; l < lookCount; l++) {
                    double lx = looks.x[l];
                    double ly = looks.y[l];
                    double lz = looks.z[l];
                    boolean itemLook = looks.item[l];
                    double d = itemLook ? item.distance(tight, ex, ey, ez, lx, ly, lz, 0.0D, exactBox, positionSlack)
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
                        double need = itemLook
                                ? item.expansion(tight, ex, ey, ez, lx, ly, lz, exactBox, positionSlack, reachLimit)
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
                        double need = Intersections.requiredExpansionRounded(ex, ey, ez, lx, ly, lz,
                                itemLook ? item.grown(tight) : box, positionSlack, Double.MAX_VALUE, MAX_EXPANSION,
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
     * True if every look the client may have picked with in this tick ({@link #evaluate}'s candidates, every trig
     * implementation) enters {@code target}'s box within {@code reachLimit} from every eye height, on every target
     * candidate: the tick's mouse-over then certainly had the target, unless a block or a nearer entity stood in front.
     * The opposite leniency of {@link #evaluate}: each box is shrunk by its candidate's radius and
     * {@link #NUMERIC_SLACK}, and the reach by the slack. The eye must be exact (no omitted position). No allocation.
     *
     * <p>A 1.21.11+ client may hold an item or not: the normal looks must pick, and each item look must either hit the
     * box within reach (its attack is then sent) or certainly miss the box grown by {@link ItemPick#BORDER} (the normal
     * pick runs). Otherwise the item pick may have found the target beyond {@link ItemPick#LIMIT}, and the client only
     * swings.
     */
    public boolean certainlyPicked(PickView view, TrackedPlayer target, double reachLimit) {
        int candidates = target.branchCount();
        if (candidates == 0) {
            return false;
        }
        int eyeCount = eyes.of(view);
        int lookCount = looks(view);
        double reach = reachLimit - NUMERIC_SLACK;
        for (int c = 0; c < candidates; c++) {
            double inset = target.branchRadius(c) + NUMERIC_SLACK;
            if (inset >= target.halfWidth() + border) {
                return false;
            }
            target.certainBox(c, box).expand(border - inset);
            if (item.active()) {
                target.branchBox(c, grown).expand(target.branchRadius(c) + ItemPick.BORDER + NUMERIC_SLACK);
            }
            for (int e = 0; e < eyeCount; e++) {
                double ey = view.y + eyes.heights[e];
                for (int l = 0; l < lookCount; l++) {
                    double d = Intersections.rayEntryDistance(view.x, ey, view.z, looks.x[l], looks.y[l], looks.z[l],
                            box);
                    if (!(d <= reach) && !(looks.item[l] && Intersections.rayEntryDistance(view.x, ey, view.z,
                            looks.x[l], looks.y[l], looks.z[l], grown) == Intersections.MISS)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * {@link #evaluate}'s shortest look distance to a target of this half width and height (a mob's, {@code MobSizes})
     * at any of {@code count} points, each its position and radius (x, y, z, r).
     */
    public double rayDistanceToPoints(PickView view, double[] points, int count, double halfWidth,
                                      double height) {
        double slack = omissionSlack(view.exact);
        double expansion = border + slack + REACH_SLACK;
        int lookCount = looks(view);
        int eyeCount = eyes.of(view);
        double best = Intersections.MISS;
        for (int e = 0; e < eyeCount; e++) {
            double ey = view.y + eyes.heights[e];
            for (int l = 0; l < lookCount; l++) {
                for (int i = 0; i < count; i++) {
                    int o = 4 * i;
                    double d;
                    if (looks.item[l]) {
                        tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth,
                                points[o] + halfWidth, points[o + 1] + height, points[o + 2] + halfWidth)
                                .expand(points[o + 3]);
                        d = item.distance(tight, view.x, ey, view.z, looks.x[l], looks.y[l], looks.z[l], 0.0D,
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

    /** {@link #minPointDistance} to the target of {@link #rayDistanceToPoints}. */
    public double pointDistanceToPoints(PickView view, double[] points, int count, double halfWidth,
                                        double height) {
        int eyeCount = eyes.of(view);
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int o = 4 * i;
            tight.set(points[o] - halfWidth, points[o + 1], points[o + 2] - halfWidth, points[o] + halfWidth,
                    points[o + 1] + height, points[o + 2] + halfWidth).expand(points[o + 3] + border);
            best = Math.min(best, nearestEye(view, eyeCount));
        }
        return Math.max(0.0D, best - (omissionSlack(view.exact) + REACH_SLACK + item.margin()));
    }
}
