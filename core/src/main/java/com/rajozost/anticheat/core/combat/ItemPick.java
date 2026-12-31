package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

/**
 * The item pick of a 1.21.11+ client: with an item in its hand that has an attack range it looks for the box grown by a
 * margin, but its hit point must be near enough. ViaVersion gives a 1.8 server's items such a range; on a modern server
 * only a spear counts. Allocation-free; one instance per player context.
 */
public final class ItemPick {

    /** By how much the pick grows a box: {@code hitboxMargin} 0.1F of ViaVersion's {@code attack_range} component. */
    public static final double BORDER = (double) 0.1F;
    /**
     * The farthest an item pick's hit point may be from the eye: {@code effectiveMaxRange + hitboxMargin}, summed as
     * floats ({@code AttackRange.isInRange}), 3.1F.
     */
    public static final double LIMIT = (double) (3.0F + 0.1F);
    /** How much farther than the survival reach an item pick's hit point may be. */
    public static final double MARGIN = LIMIT - AttackResult.SURVIVAL_REACH;
    /**
     * The farthest an item pick's hit point lies from where the look enters the box grown by {@link #BORDER}: at
     * most a quarter (0.1 of 0.4) of the way from there to the centre of a player's box, 1.15 from its corners.
     */
    public static final double DEPTH = 0.3D;

    /**
     * How much nearer to the eye an item pick's hit point may be, along the unit look, than where the look enters the
     * box grown by {@link #BORDER}: a quarter of the way to the centre of a player's box ({@link #DEPTH}), of
     * which only the part back along the look counts.
     */
    public static double depth(double lookX, double lookY, double lookZ) {
        return 0.25D * ((Aabb.PLAYER_HALF_WIDTH + BORDER) * (Math.abs(lookX) + Math.abs(lookZ))
                + (0.5D * Aabb.PLAYER_HEIGHT + BORDER) * Math.abs(lookY));
    }

    /** By how much a spear grows a box ({@code attack_range} of {@code Item.Properties.spear}, 1.21.11+). */
    private static final double SPEAR_BORDER = 0.125D;
    /** The most that brings the box's nearest point nearer: at a corner. */
    public static final double SPEAR_MARGIN = SPEAR_BORDER * Math.sqrt(3.0D);

    private static final double MAX_EXPANSION = 3.0D;
    private static final double EXPANSION_PRECISION = 1.0e-4D;

    private boolean active;
    /** What an item pick grows a box by: {@link #BORDER}, or a spear's ({@link AttackGeometry#setSpear}). */
    private double itemBorder = BORDER;
    private double spearExtra;
    // distance(): the real box, the box grown by the margin, the hit point's clip.
    private final Aabb itemReal = new Aabb();
    private final Aabb itemBox = new Aabb();
    private final Aabb itemScratch = new Aabb();
    private final Aabb rounded = new Aabb();

    /** The next evaluations are of a client that picks with its item's range, or not. */
    void setActive(boolean active) {
        this.active = active;
    }

    /**
     * True for a 1.21.11+ client, which may pick with an item's attack range ({@link Protocols#picksWithItemRange}).
     */
    boolean active() {
        return active;
    }

    /** {@link AttackGeometry#setSpear}; true if the client picks with one now and did not before, or the other way. */
    boolean setSpear(double extra) {
        boolean spear = extra > 0.0D;
        boolean changed = spear != spearExtra > 0.0D;
        if (changed) {
            active = spear;
            itemBorder = spear ? SPEAR_BORDER : BORDER;
        }
        spearExtra = extra;
        return changed;
    }

    /** How much an attack's nearest point may lie beyond the reach: {@link #MARGIN} for an item pick, else 0. */
    double margin() {
        return spearExtra > 0.0D ? spearExtra + SPEAR_MARGIN : active ? MARGIN : 0.0D;
    }

    /** What the item pick grows a box by. */
    double border() {
        return itemBorder;
    }

    /** The box {@code tight} as the item pick grows it, for how far a look that misses it is off. */
    Aabb grown(Aabb tight) {
        return itemBox.copyFrom(tight).expand(itemBorder + AttackGeometry.REACH_SLACK);
    }

    /**
     * An item look's distance ({@link PickLooks#item}): the distance from the eye to the hit point a 1.21.11+ client's
     * item pick puts on {@code tight} grown by {@code grow}, less {@link #MARGIN}, so that within the reach limit means
     * within {@link #LIMIT}; {@link Intersections#MISS} when the look misses the box grown by {@link #BORDER} (the item
     * pick finds nothing and the client falls back to the normal pick, the other looks). The client's own hit point
     * ({@link #hitDistance}) when the eye and the box are exact ({@code exact}), else the box's nearest point less
     * {@code slack}, which no hit point on it is nearer than. Never below 0. No allocation. For a spear ({@link
     * AttackGeometry#setSpear}) how far the grown box is, less what its ray goes beyond the reach.
     */
    double distance(Aabb tight, double ex, double ey, double ez, double lx, double ly, double lz, double grow,
                    boolean exact, double slack) {
        itemReal.copyFrom(tight).expand(grow);
        itemBox.copyFrom(itemReal).expand(itemBorder + AttackGeometry.REACH_SLACK);
        double entry = Intersections.rayEntryDistanceRounded(ex, ey, ez, lx, ly, lz, itemBox, slack, rounded);
        if (entry == Intersections.MISS || spearExtra > 0.0D) {
            return entry == Intersections.MISS ? entry : Math.max(0.0D, entry - spearExtra);
        }
        double d = exact ? hitDistance(ex, ey, ez, lx, ly, lz, itemReal, itemScratch) : Intersections.MISS;
        if (d == Intersections.MISS) {
            d = Intersections.pointDistance(ex, ey, ez, itemReal) - slack;
        }
        return Math.max(0.0D, d - AttackGeometry.REACH_SLACK - MARGIN);
    }

    /**
     * {@link AttackResult#reachExpansion} of an item look: the smallest growth of {@code tight} after which its
     * {@link #distance} is within {@code limit}, by bisection to {@link #EXPANSION_PRECISION}.
     */
    double expansion(Aabb tight, double ex, double ey, double ez, double lx, double ly, double lz, boolean exact,
                     double slack, double limit) {
        if (distance(tight, ex, ey, ez, lx, ly, lz, 0.0D, exact, slack) <= limit) {
            return 0.0D;
        }
        if (!(distance(tight, ex, ey, ez, lx, ly, lz, MAX_EXPANSION, exact, slack) <= limit)) {
            return MAX_EXPANSION;
        }
        double lo = 0.0D;
        double hi = MAX_EXPANSION;
        while (hi - lo > EXPANSION_PRECISION) {
            double mid = 0.5D * (lo + hi);
            if (distance(tight, ex, ey, ez, lx, ly, lz, mid, exact, slack) <= limit) {
                hi = mid;
            } else {
                lo = mid;
            }
        }
        return hi;
    }

    /**
     * The distance from the eye to the hit point a 1.21.11+ client's item pick ({@code AttackRange.getClosesetHit},
     * {@code ProjectileUtil.getManyEntityHitResult}) puts on {@code real}, for a ray at least 3 long: the eye inside
     * the box is a hit at the eye; a ray that enters the box within its length hits it there; one that ends in the box
     * grown by {@link #BORDER} hits where the line from its entry into that box to the box's centre enters the real
     * box. The ray's length, {@code 3 + max(0, getKnownMovement() . look)}, is not known here (the client's motion
     * includes knockback and pushes), so every length from 3 up is allowed: the nearer of the two hit points when
     * either may be the client's. The attack is sent if the result is within {@link #LIMIT} ({@code
     * Minecraft.startAttack}). Blocks are not considered (a block only stops the pick). {@link Intersections#MISS} when
     * the look misses the grown box. {@code grown} is overwritten; no allocation.
     */
    public static double hitDistance(double ex, double ey, double ez, double lx, double ly, double lz, Aabb real,
                                     Aabb grown) {
        if (real.contains(ex, ey, ez)) {
            return 0.0D;
        }
        double onBox = Intersections.rayEntryDistance(ex, ey, ez, lx, ly, lz, real);
        if (onBox <= AttackResult.SURVIVAL_REACH) {
            // Every ray is at least this long: the exact hit.
            return onBox;
        }
        grown.copyFrom(real).expand(BORDER);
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
     * How many times farther from the box's centre than the hit point (relative to the target's position) the line
     * through both leaves the box grown by {@code border}: where the item pick entered it. 1 for a hit point that
     * is not on the real box ({@link HitPoints#SLACK} and {@code rounding}: the packet's), which no margin hit gives.
     */
    static double entryScale(float hitX, float hitY, float hitZ, double rounding, double border, double halfWidth,
                             double height) {
        double x = Math.abs(hitX);
        double y = Math.abs(hitY - 0.5D * height);
        double z = Math.abs(hitZ);
        double halfHeight = 0.5D * height;
        if (!(Math.abs(Math.max(Math.max(x, z) - halfWidth, y - halfHeight)) <= HitPoints.SLACK + rounding)) {
            return 1.0D;
        }
        // y / x: infinite for a hit point straight above, below or beside the centre, so that axis never bounds it.
        return Math.min((halfHeight + border) / y,
                Math.min((halfWidth + border) / x, (halfWidth + border) / z));
    }

    /**
     * The farthest that entry can be from the client's own for a hit point off by {@code rounding}: grown with the line
     * by at most {@link #entryScale} on the box's narrowest side, and by what the scale itself is off along the line.
     */
    static double entryRounding(double rounding, double border, double halfWidth, double height) {
        double least = Math.min(halfWidth, 0.5D * height);
        double farthest = Math.sqrt(2.0D * halfWidth * halfWidth + 0.25D * height * height);
        return rounding * (least + border) / least * (1.0D + farthest / least);
    }
}
