package com.rajozost.anticheat.geometry;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntersectionsTest {

    private final Aabb box = new Aabb().set(-0.4, 0.0, -0.4, 0.4, 2.0, 0.4);

    @Test
    void straightHitReturnsDistanceToFace() {
        double d = Intersections.rayEntryDistance(0, 1, -3, 0, 0, 1, box);
        assertEquals(2.6, d, 1e-12);
    }

    @Test
    void originInsideIsDistanceZero() {
        assertEquals(0.0, Intersections.rayEntryDistance(0, 1, 0, 1, 0, 0, box));
    }

    @Test
    void rayPointingAwayMisses() {
        assertEquals(Intersections.MISS, Intersections.rayEntryDistance(0, 1, -3, 0, 0, -1, box));
    }

    @Test
    void grazingEdgeCountsAsHit() {
        double d = Intersections.rayEntryDistance(0.4, 1, -3, 0, 0, 1, box);
        assertEquals(2.6, d, 1e-12);
    }

    @Test
    void pointDistance() {
        assertEquals(0.0, Intersections.pointDistance(0, 1, 0, box));
        assertEquals(1.0, Intersections.pointDistance(1.4, 1, 0, box), 1e-12);
        assertEquals(Math.sqrt(2), Intersections.pointDistance(1.4, 3.0, 0, box), 1e-12);
    }

    @Test
    void rayEntryMatchesBruteForceMarching() {
        Random random = new Random(7);
        int compared = 0;
        for (int i = 0; i < 20_000; i++) {
            double ox = (random.nextDouble() - 0.5) * 8;
            double oy = random.nextDouble() * 4 - 1;
            double oz = (random.nextDouble() - 0.5) * 8;
            // Aim roughly at the box so a good share of rays hit.
            double tx = (random.nextDouble() - 0.5) * 1.2;
            double ty = random.nextDouble() * 2.4 - 0.2;
            double tz = (random.nextDouble() - 0.5) * 1.2;
            double dx = tx - ox, dy = ty - oy, dz = tz - oz;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            dx /= len;
            dy /= len;
            dz /= len;
            double exact = Intersections.rayEntryDistance(ox, oy, oz, dx, dy, dz, box);
            double marched = Intersections.MISS;
            double step = 1e-4;
            for (double t = 0; t < 10; t += step) {
                if (box.contains(ox + dx * t, oy + dy * t, oz + dz * t)) {
                    marched = t;
                    break;
                }
            }
            if (marched == Intersections.MISS) {
                // Marching can only miss grazing hits; the analytic result must then be a hit within one step of
                // the surface or a miss.
                assertTrue(exact == Intersections.MISS || isOnSurface(ox + dx * exact, oy + dy * exact, oz + dz * exact));
            } else {
                assertEquals(marched, exact, 2 * step);
                compared++;
            }
        }
        assertTrue(compared > 3000, "too few hits compared: " + compared);
    }

    @Test
    void requiredExpansionFindsSmallestHittingBox() {
        Aabb scratch = new Aabb();
        // Ray passing 0.25 to the side of the box's +X face.
        double e = Intersections.requiredExpansion(0.65, 1, -3, 0, 0, 1, box, 3.0, 1e-6, scratch);
        assertEquals(0.25, e, 1e-5);
        assertEquals(0.0, Intersections.requiredExpansion(0, 1, -3, 0, 0, 1, box, 3.0, 1e-6, scratch));
    }

    @Test
    void requiredExpansionWithinFindsSmallestBoxEnteredInReach() {
        Aabb scratch = new Aabb();
        double entry = Intersections.rayEntryDistance(0, 1, -3.5, 0, 0, 1, box);
        // Head-on: growing the box by e moves the entry e closer.
        double e = Intersections.requiredExpansionWithin(0, 1, -3.5, 0, 0, 1, box, entry - 0.07, 3.0, 1e-6, scratch);
        assertEquals(0.07, e, 1e-5);
        assertEquals(0.0, Intersections.requiredExpansionWithin(0, 1, -3.5, 0, 0, 1, box, entry, 3.0, 1e-6, scratch));
        // A ray that misses needs at least what it takes to hit at all.
        double hit = Intersections.requiredExpansion(0.65, 1, -3, 0, 0, 1, box, 3.0, 1e-6, scratch);
        assertTrue(Intersections.requiredExpansionWithin(0.65, 1, -3, 0, 0, 1, box, 3.0, 3.0, 1e-6, scratch) >= hit);
    }

    private boolean isOnSurface(double x, double y, double z) {
        double eps = 1e-6;
        return x >= box.minX - eps && x <= box.maxX + eps && y >= box.minY - eps && y <= box.maxY + eps
                && z >= box.minZ - eps && z <= box.maxZ + eps;
    }

    /** Brute force: first sample along the ray within r of the box (the exact union over origins in the ball). */
    private static double sampledRounded(double ox, double oy, double oz, double dx, double dy, double dz, Aabb b,
                                         double r, double step, double max) {
        for (double t = 0.0D; t <= max; t += step) {
            if (Intersections.pointDistance(ox + t * dx, oy + t * dy, oz + t * dz, b) <= r) {
                return t;
            }
        }
        return Intersections.MISS;
    }

    @Test
    void roundedEntryMatchesBruteForce() {
        Random random = new Random(7);
        Aabb scratch = new Aabb();
        double step = 1.0e-4D;
        int hits = 0;
        int corner = 0;
        for (int i = 0; i < 4000; i++) {
            double ox = (random.nextDouble() - 0.5) * 8;
            double oy = 1.0 + (random.nextDouble() - 0.5) * 6;
            double oz = (random.nextDouble() - 0.5) * 8;
            // Aim near the box, often at an edge or corner.
            double tx = (random.nextDouble() - 0.5) * 1.1;
            double ty = random.nextDouble() * 2.3 - 0.15;
            double tz = (random.nextDouble() - 0.5) * 1.1;
            double dx = tx - ox;
            double dy = ty - oy;
            double dz = tz - oz;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            dx /= len;
            dy /= len;
            dz /= len;
            double r = 0.03;
            double exact = Intersections.rayEntryDistanceRounded(ox, oy, oz, dx, dy, dz, box, r, scratch);
            double sampled = sampledRounded(ox, oy, oz, dx, dy, dz, box, r, step, 8.0);
            if (exact == Intersections.MISS) {
                // A miss may only graze within the sampling step.
                assertTrue(sampled == Intersections.MISS
                                || sampledRounded(ox, oy, oz, dx, dy, dz, box, r - 1e-6, step, 8.0)
                                == Intersections.MISS, "miss " + i);
                continue;
            }
            hits++;
            double px = ox + exact * dx;
            double py = oy + exact * dy;
            double pz = oz + exact * dz;
            int outside = (px < box.minX || px > box.maxX ? 1 : 0) + (py < box.minY || py > box.maxY ? 1 : 0)
                    + (pz < box.minZ || pz > box.maxZ ? 1 : 0);
            if (outside >= 2) {
                corner++;
            }
            assertEquals(r, Math.max(r, Intersections.pointDistance(px, py, pz, box)), 1e-9, "entry within r " + i);
            assertTrue(sampled != Intersections.MISS && sampled >= exact - 1e-9 && sampled <= exact + step + 1e-9,
                    "case " + i + ": exact " + exact + " sampled " + sampled);
            // Never farther than the old cube growth, never nearer than the box itself.
            assertTrue(exact >= Intersections.rayEntryDistance(ox, oy, oz, dx, dy, dz,
                    scratch.copyFrom(box).expand(r)) - 1e-12);
        }
        assertTrue(hits > 1000 && corner > 50, hits + " hits, " + corner + " at edges");
    }

    @Test
    void roundedCornerIsFartherThanCubeCorner() {
        Aabb scratch = new Aabb();
        // Straight at the (maxX, maxY, maxZ) corner along the diagonal, from outside.
        double d = 1.0 / Math.sqrt(3.0);
        double ox = 0.4 + 2 * d;
        double oy = 2.0 + 2 * d;
        double oz = 0.4 + 2 * d;
        double cube = Intersections.rayEntryDistance(ox, oy, oz, -d, -d, -d,
                scratch.copyFrom(box).expand(0.03));
        double ball = Intersections.rayEntryDistanceRounded(ox, oy, oz, -d, -d, -d, box, 0.03, scratch);
        assertEquals(2.0 - 0.03 * Math.sqrt(3.0), cube, 1e-12);
        assertEquals(2.0 - 0.03, ball, 1e-12);
    }

    @Test
    void roundedWithoutRadiusIsTheBox() {
        Aabb scratch = new Aabb();
        assertEquals(2.6, Intersections.rayEntryDistanceRounded(0, 1, -3, 0, 0, 1, box, 0.0, scratch), 1e-12);
        assertEquals(0.0, Intersections.rayEntryDistanceRounded(0, 1, -0.42, 0, 0, -1, box, 0.03, scratch));
    }
}
