package com.rajozost.anticheat.geometry;

/**
 * Allocation-free distance and intersection queries between points, rays and {@link Aabb}s.
 */
public final class Intersections {

    /** Returned by {@link #rayEntryDistance} when the ray misses the box. */
    public static final double MISS = Double.POSITIVE_INFINITY;

    private Intersections() {
    }

    /**
     * Distance along a ray from origin {@code (ox, oy, oz)} with unit direction {@code (dx, dy, dz)} to where it enters
     * {@code box}. Returns 0 when the origin is inside the box (the client treats that as a hit at distance 0) and
     * {@link #MISS} when the ray never touches the box in front of the origin. Boundary contact counts as a hit,
     * matching the inclusive face tests of the client's {@code AxisAlignedBB.calculateIntercept}.
     */
    public static double rayEntryDistance(double ox, double oy, double oz,
                                          double dx, double dy, double dz,
                                          Aabb box) {
        if (box.contains(ox, oy, oz)) {
            return 0.0D;
        }
        double tMin = 0.0D;
        double tMax = Double.POSITIVE_INFINITY;

        // X slab
        if (dx == 0.0D) {
            if (ox < box.minX || ox > box.maxX) {
                return MISS;
            }
        } else {
            double inv = 1.0D / dx;
            double t1 = (box.minX - ox) * inv;
            double t2 = (box.maxX - ox) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return MISS;
            }
        }

        // Y slab
        if (dy == 0.0D) {
            if (oy < box.minY || oy > box.maxY) {
                return MISS;
            }
        } else {
            double inv = 1.0D / dy;
            double t1 = (box.minY - oy) * inv;
            double t2 = (box.maxY - oy) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return MISS;
            }
        }

        // Z slab
        if (dz == 0.0D) {
            if (oz < box.minZ || oz > box.maxZ) {
                return MISS;
            }
        } else {
            double inv = 1.0D / dz;
            double t1 = (box.minZ - oz) * inv;
            double t2 = (box.maxZ - oz) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return MISS;
            }
        }
        return tMin;
    }

    /** Euclidean distance from a point to the closest point of {@code box}; 0 when inside or on the surface. */
    public static double pointDistance(double px, double py, double pz, Aabb box) {
        double cx = px < box.minX ? box.minX - px : (px > box.maxX ? px - box.maxX : 0.0D);
        double cy = py < box.minY ? box.minY - py : (py > box.maxY ? py - box.maxY : 0.0D);
        double cz = pz < box.minZ ? box.minZ - pz : (pz > box.maxZ ? pz - box.maxZ : 0.0D);
        return Math.sqrt(cx * cx + cy * cy + cz * cz);
    }

    /**
     * Smallest uniform expansion of {@code box} for which the ray hits it, found by bisection to {@code precision}.
     * Returns 0 when the ray already hits, and {@code maxExpansion} when even that expansion misses. {@code scratch} is
     * overwritten.
     */
    public static double requiredExpansion(double ox, double oy, double oz,
                                           double dx, double dy, double dz,
                                           Aabb box, double maxExpansion, double precision, Aabb scratch) {
        if (rayEntryDistance(ox, oy, oz, dx, dy, dz, box) != MISS) {
            return 0.0D;
        }
        if (rayEntryDistance(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(maxExpansion)) == MISS) {
            return maxExpansion;
        }
        double lo = 0.0D;
        double hi = maxExpansion;
        while (hi - lo > precision) {
            double mid = (lo + hi) * 0.5D;
            if (rayEntryDistance(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(mid)) == MISS) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return hi;
    }

    /**
     * Smallest uniform expansion of {@code box} for which the ray enters it within {@code maxDistance}, found by
     * bisection to {@code precision}. Returns 0 when it already does, and {@code maxExpansion} when even that expansion
     * does not. Growing a box only moves the entry point closer, so the predicate is monotone. {@code scratch} is
     * overwritten.
     */
    public static double requiredExpansionWithin(double ox, double oy, double oz,
                                                 double dx, double dy, double dz,
                                                 Aabb box, double maxDistance, double maxExpansion, double precision,
                                                 Aabb scratch) {
        if (rayEntryDistance(ox, oy, oz, dx, dy, dz, box) <= maxDistance) {
            return 0.0D;
        }
        if (rayEntryDistance(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(maxExpansion)) > maxDistance) {
            return maxExpansion;
        }
        double lo = 0.0D;
        double hi = maxExpansion;
        while (hi - lo > precision) {
            double mid = (lo + hi) * 0.5D;
            if (rayEntryDistance(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(mid)) > maxDistance) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return hi;
    }

    /**
     * Distance along a ray from {@code (ox, oy, oz)} with direction {@code (dx, dy, dz)} (as {@link #rayEntryDistance})
     * to where it enters {@code box} grown by a ball of radius {@code r}: every point within {@code r} of the box. This
     * is the exact union, over every origin within {@code r} of the given one, of the ray's entry into {@code box}
     * (a ray from {@code o + v} enters {@code box} where the ray from {@code o} enters {@code box - v}). Growing the
     * box by {@code r} on every axis instead also admits origins up to {@code r * sqrt(3)} away at its edges and
     * corners. 0 when the origin is within {@code r} of the box, {@link #MISS} when the ray never comes that close.
     * {@code scratch} is overwritten.
     */
    public static double rayEntryDistanceRounded(double ox, double oy, double oz,
                                                 double dx, double dy, double dz,
                                                 Aabb box, double r, Aabb scratch) {
        if (r <= 0.0D) {
            return rayEntryDistance(ox, oy, oz, dx, dy, dz, box);
        }
        if (pointDistance(ox, oy, oz, box) <= r) {
            return 0.0D;
        }
        // The rounded box lies inside the box grown by r on every axis: a ray that misses that misses it too, and an
        // entry through a face of it (the entry point within the box's extent on the other two axes) is exact.
        double t = rayEntryDistance(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(r));
        if (t == MISS) {
            return MISS;
        }
        double px = ox + t * dx;
        double py = oy + t * dy;
        double pz = oz + t * dz;
        int outside = (px < box.minX || px > box.maxX ? 1 : 0) + (py < box.minY || py > box.maxY ? 1 : 0)
                + (pz < box.minZ || pz > box.maxZ ? 1 : 0);
        if (outside <= 1) {
            return t;
        }
        // Rounded box = the three boxes grown by r along one axis, the 12 edge cylinders and the 8 corner balls; each
        // is convex, so the ray enters the union where it first enters one of them.
        double best = rayEntryDistance(ox, oy, oz, dx, dy, dz,
                scratch.set(box.minX - r, box.minY, box.minZ, box.maxX + r, box.maxY, box.maxZ));
        best = Math.min(best, rayEntryDistance(ox, oy, oz, dx, dy, dz,
                scratch.set(box.minX, box.minY - r, box.minZ, box.maxX, box.maxY + r, box.maxZ)));
        best = Math.min(best, rayEntryDistance(ox, oy, oz, dx, dy, dz,
                scratch.set(box.minX, box.minY, box.minZ - r, box.maxX, box.maxY, box.maxZ + r)));
        double rr = r * r;
        for (int i = 0; i < 4; i++) {
            double x = (i & 1) == 0 ? box.minX : box.maxX;
            double y = (i & 1) == 0 ? box.minY : box.maxY;
            double yz = (i & 2) == 0 ? box.minY : box.maxY;
            double z = (i & 2) == 0 ? box.minZ : box.maxZ;
            // The four edges along x (y, z fixed), along y (x, z fixed) and along z (x, y fixed).
            best = Math.min(best, cylinder(oy - y, oz - z, dy, dz, ox, dx, box.minX, box.maxX, rr));
            best = Math.min(best, cylinder(ox - x, oz - z, dx, dz, oy, dy, box.minY, box.maxY, rr));
            best = Math.min(best, cylinder(ox - x, oy - yz, dx, dy, oz, dz, box.minZ, box.maxZ, rr));
        }
        for (int i = 0; i < 8; i++) {
            double cx = (i & 1) == 0 ? box.minX : box.maxX;
            double cy = (i & 2) == 0 ? box.minY : box.maxY;
            double cz = (i & 4) == 0 ? box.minZ : box.maxZ;
            best = Math.min(best, ball(ox - cx, oy - cy, oz - cz, dx, dy, dz, rr));
        }
        return best;
    }

    /**
     * First {@code t >= 0} where a ray is within {@code sqrt(rr)} of an axis-aligned segment: {@code (u, v)} is the
     * origin relative to the segment's line in the two other axes, {@code (du, dv)} the direction there, and the
     * entry must lie within {@code [lo, hi]} along the axis ({@code w + t * dw}). Entries through the segment's ends
     * are the corner balls' ({@link #ball}). The origin is outside (checked by the caller).
     */
    private static double cylinder(double u, double v, double du, double dv, double w, double dw,
                                   double lo, double hi, double rr) {
        double a = du * du + dv * dv;
        if (a == 0.0D) {
            return MISS;
        }
        double b = u * du + v * dv;
        double c = u * u + v * v - rr;
        double disc = b * b - a * c;
        if (disc < 0.0D) {
            return MISS;
        }
        double t = (-b - Math.sqrt(disc)) / a;
        if (t < 0.0D) {
            return MISS;
        }
        double along = w + t * dw;
        return along >= lo && along <= hi ? t : MISS;
    }

    /** First {@code t >= 0} where a ray from {@code (x, y, z)} relative to a ball's centre is within it. */
    private static double ball(double x, double y, double z, double dx, double dy, double dz, double rr) {
        double a = dx * dx + dy * dy + dz * dz;
        double b = x * dx + y * dy + z * dz;
        double c = x * x + y * y + z * z - rr;
        double disc = b * b - a * c;
        if (disc < 0.0D) {
            return MISS;
        }
        double t = (-b - Math.sqrt(disc)) / a;
        return t >= 0.0D ? t : MISS;
    }

    /**
     * {@link #requiredExpansion} for {@code box} grown by a ball of radius {@code r} ({@link #rayEntryDistanceRounded}):
     * the smallest uniform growth of {@code box} after which the rounded box is entered within {@code maxDistance}
     * ({@link Double#MAX_VALUE}: entered at all). {@code scratch} and
     * {@code scratch2} are overwritten.
     */
    public static double requiredExpansionRounded(double ox, double oy, double oz,
                                                  double dx, double dy, double dz,
                                                  Aabb box, double r, double maxDistance, double maxExpansion,
                                                  double precision, Aabb scratch, Aabb scratch2) {
        if (rayEntryDistanceRounded(ox, oy, oz, dx, dy, dz, box, r, scratch2) <= maxDistance) {
            return 0.0D;
        }
        if (rayEntryDistanceRounded(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(maxExpansion), r, scratch2)
                > maxDistance) {
            return maxExpansion;
        }
        double lo = 0.0D;
        double hi = maxExpansion;
        while (hi - lo > precision) {
            double mid = (lo + hi) * 0.5D;
            if (rayEntryDistanceRounded(ox, oy, oz, dx, dy, dz, scratch.copyFrom(box).expand(mid), r, scratch2)
                    > maxDistance) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return hi;
    }
}
