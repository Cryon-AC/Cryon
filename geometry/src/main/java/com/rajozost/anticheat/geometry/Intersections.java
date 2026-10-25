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
}
