package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * Where a right click's hit point ({@code C02 INTERACT_AT}) lies against the eyes and looks of {@link AttackGeometry}.
 * One instance per player context, no allocation.
 */
public final class HitPointGeometry {

    private final AttackGeometry geometry;
    private final EyeHeights eyes;
    private final PickLooks looks;

    HitPointGeometry(AttackGeometry geometry, EyeHeights eyes, PickLooks looks) {
        this.geometry = geometry;
        this.eyes = eyes;
        this.looks = looks;
    }

    /**
     * Smallest distance from the eye heights of the sneak state ({@link AttackGeometry#evaluate}'s) to a right click's
     * hit point ({@code C02 INTERACT_AT}, relative to the target's position on the client) over every target candidate,
     * less each candidate's radius, the omission slack, {@link AttackGeometry#REACH_SLACK}, {@link HitPoints#SLACK} and
     * {@code rounding} ({@code Translation.hitPointRounding}).
     * The client's mouse-over puts the hit point on its look ray at most the entity reach from the eye, so a legitimate
     * value never exceeds it. A hit point that is not a finite number (no client computes one) is infinitely far.
     */
    public double distance(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ, double rounding) {
        if (!HitPoints.finite(hitX, hitY, hitZ)) {
            return Double.POSITIVE_INFINITY;
        }
        double slack = geometry.eyeSlack().of(view.exact) + AttackGeometry.REACH_SLACK + HitPoints.SLACK + rounding;
        int eyeCount = eyes.of(view);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double dx = target.branchX(c) + hitX - view.x;
            double dz = target.branchZ(c) + hitZ - view.z;
            double py = target.branchY(c) + hitY - view.y;
            double flat = dx * dx + dz * dz;
            for (int e = 0; e < eyeCount; e++) {
                double dy = py - eyes.heights[e];
                best = Math.min(best, Math.sqrt(flat + dy * dy) - target.branchRadius(c) - slack);
            }
        }
        return Math.max(0.0D, best);
    }

    /**
     * MisplaceA: distance from a right click's hit point ({@code C02 INTERACT_AT}, relative to the target's position on
     * the client) to the nearest legitimate look ray, over every client view of the target (branch), both eye heights
     * when the sneak state is uncertain and every look candidate of {@link AttackGeometry#evaluate}, less the branch
     * radius, the omission slack, {@link HitPoints#SLACK} and {@code rounding}; never below 0. {@code getMouseOver}
     * puts the hit point on the ray from the eye ({@code calculateIntercept} of the segment eye to eye + look x block
     * reach), so for a legitimate client branch position + hit point lies on one of these rays (in front of the eye). A
     * shown target moved by {@code d} is off by the part of {@code d} across the ray.
     *
     * <p>An item look ({@link PickLooks#item}) that only entered the box grown by {@link ItemPick#BORDER} puts the hit
     * point where the line from that entry to the box's centre enters the real box ({@link ItemPick#hitDistance}). The
     * line runs through the hit point, so the entry is known exactly and must lie on the ray instead.
     */
    public double offRays(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ, double rounding) {
        double slack = geometry.eyeSlack().of(view.exact) + AttackGeometry.REACH_SLACK + HitPoints.SLACK + rounding;
        int eyeCount = eyes.of(view);
        int lookCount = geometry.looks(view);
        // The item pick's entry into the grown box, for the two heights the client may show the target with.
        boolean item = geometry.itemPick();
        double margin = geometry.itemMargin();
        double tallest = target.height();
        double least = target.certainHeight();
        double kTall = item ? ItemPick.entryScale(hitX, hitY, hitZ, rounding, margin, target.halfWidth(), tallest) : 0.0D;
        double kLeast = !item ? 0.0D : least == tallest ? kTall
                : ItemPick.entryScale(hitX, hitY, hitZ, rounding, margin, target.halfWidth(), least);
        double entrySlack = rounding == 0.0D ? 0.0D : ItemPick.entryRounding(rounding, margin, target.halfWidth(), least);
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            double hx = target.branchX(c) + hitX - view.x;
            double hz = target.branchZ(c) + hitZ - view.z;
            double radius = target.branchRadius(c);
            for (int e = 0; e < eyeCount; e++) {
                double hy = target.branchY(c) + hitY - view.y - eyes.heights[e];
                for (int l = 0; l < lookCount; l++) {
                    double off = offRay(hx, hy, hz, l);
                    if (looks.item[l]) {
                        // Entry = centre + (hit - centre) * k, so (k - 1) * (hit - centre) before the hit point.
                        double k = kTall - 1.0D;
                        off = Math.min(off, offRay(hx + hitX * k, hy + (hitY - 0.5D * tallest) * k, hz + hitZ * k, l)
                                - entrySlack);
                        if (least != tallest) {
                            k = kLeast - 1.0D;
                            off = Math.min(off,
                                    offRay(hx + hitX * k, hy + (hitY - 0.5D * least) * k, hz + hitZ * k, l)
                                            - entrySlack);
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

    /**
     * Distance of a point (relative to the eye) from the ray along look {@code l}; from the eye if it lies behind it.
     */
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
     * Reach by a moved box, for a right click's hit point outside the vanilla box ({@link HitPoints#outside}): how far
     * the client's box can have been moved towards the attacker for the hit point (relative to the target's position on
     * the client, which such a client keeps) to lie on it, over every client view of the target and both eye heights
     * when the sneak state is uncertain. Towards the attacker is one of two lines: horizontally from the target towards
     * the attacker (as Misplace moves the whole target), or back along the ray from the eye through the hit point (the
     * box shown closer along the look). Either may be off by {@link HitPoints#MOVE_DIRECTION_SLACK} plus the view's own
     * uncertainty per block moved ({@link HitPoints#movedEntry}). A Reach module that moves the box (Drip Lite) leaves
     * every hit point on such a move; a grown box (Hitboxes) also puts points above, below or behind the vanilla box,
     * where none reaches. Returns the move (0 for a point on the vanilla box), {@link Double#POSITIVE_INFINITY} when no
     * move explains the point or the move is over {@link HitPoints#MAX_MOVE}.
     */
    public double movedBox(PickView view, TrackedPlayer target, float hitX, float hitY, float hitZ, double rounding) {
        if (!HitPoints.finite(hitX, hitY, hitZ)) {
            return Double.POSITIVE_INFINITY;
        }
        double border = geometry.border();
        double out = HitPoints.outside(hitX, hitY, hitZ, rounding, border, target.halfWidth(), target.height());
        if (out <= 0.0D) {
            return 0.0D;
        }
        int eyeCount = eyes.of(view);
        double omitted = geometry.eyeSlack().of(view.exact);
        double half = target.halfWidth() + border + HitPoints.SLACK + rounding;
        double bottom = -border - HitPoints.SLACK - rounding;
        double top = target.height() + border + HitPoints.SLACK + rounding;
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
                double ry = hitY - (view.y + eyes.heights[e] - target.branchY(c));
                double rz = hitZ - az;
                double length = Math.sqrt(rx * rx + ry * ry + rz * rz);
                if (length > 1.0e-6D) {
                    best = Math.min(best, HitPoints.movedEntry(hitX, hitY, hitZ, rx / length, ry / length, rz / length,
                            angle, angle, half, bottom, top));
                }
            }
        }
        return best > HitPoints.MAX_MOVE ? Double.POSITIVE_INFINITY : best;
    }
}
