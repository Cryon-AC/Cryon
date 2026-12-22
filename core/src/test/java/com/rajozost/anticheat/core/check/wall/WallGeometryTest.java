package com.rajozost.anticheat.core.check.wall;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WallGeometryTest {

    private final Set<Long> solid = new HashSet<>();
    private final BlockView view = (x, y, z, acked) -> solid.contains(key(x, y, z));

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    solid.add(key(x, y, z));
                }
            }
        }
    }

    /** Eye points of a player standing at (x, y, z), with a little position slack. */
    private static double[] eye(double x, double y, double z) {
        double e = 1.62D;
        return new double[]{x - 0.001, y + e - 0.001, z - 0.001, x + 0.001, y + e + 0.001, z + 0.001};
    }

    /** A player's box standing at (x, y, z), grown by the collision border. */
    private static double[] player(double x, double y, double z) {
        return new double[]{x - 0.4, y - 0.1, z - 0.4, x + 0.4, y + 1.9, z + 0.4};
    }

    private String plane(double[] eye, double[] target) {
        long p = WallGeometry.blockingPlane(eye, target, view, 0L);
        return p == WallGeometry.NONE ? "none" : WallGeometry.describe(p);
    }

    /**
     * The layers tried per axis are bounded (found by the packet fuzzer, docs/FUZZ.md): before, an eye far from the
     * target (a position the client claims) walked every block layer in between, per part and axis, on the main
     * thread. A wall right in front is still found, one beyond the bound is not looked for.
     */
    @Test
    void farTargetsCostBoundedWorkAndNearWallsStillProve() {
        int[] calls = new int[1];
        BlockView counting = (x, y, z, acked) -> {
            calls[0]++;
            return solid.contains(key(x, y, z));
        };
        double[] eye = eye(0.5, 64, 0.5);
        for (double far : new double[]{1.0e4, 2.9e7, -2.9e7, 1.0e300, -1.0e300}) {
            calls[0] = 0;
            assertEquals(WallGeometry.NONE, WallGeometry.blockingPlane(eye, player(far, 64, far), counting, 0L));
            assertEquals(WallGeometry.NONE, WallGeometry.blockingPlane(player(far, 64, far), eye, counting, 0L));
            assertNull(WallGeometry.prove(eye, player(far, 64, 0.5),
                    (e, part) -> WallGeometry.blockingPlane(e, part, counting, 0L), true, new WallGeometry.Scratch()));
            // Without the bound: one block lookup per layer and part, millions at 2.9e7 (the world border).
            assertTrue(calls[0] < MAX_CALLS, far + ": " + calls[0] + " block lookups");
        }
        fill(2, 0, -3, 2, 255, 3);
        assertEquals("x=2 (+)", plane(eye, player(3.5, 64, 0.5)));
        // Beyond the bound: the wall at x = 20 is not looked for (no flag; Reach judges a hit from there).
        solid.clear();
        fill(20, 62, -3, 20, 68, 3);
        assertEquals("none", plane(eye, player(21.5, 64, 0.5)));
        // Inside the bound, past any reach: still proven.
        solid.clear();
        fill(12, 62, -3, 12, 68, 3);
        assertEquals("x=12 (+)", plane(eye, player(13.5, 64, 0.5)));
    }

    @Test
    void aTargetThatMayBeAnywhereCostsBoundedWork() {
        // PacketFuzzTest.versionsChaos seed 4000029: a candidate with radius 1.4E17 had 2^64 cells per layer, 0 in a long.
        int[] calls = new int[1];
        BlockView counting = new BlockView() {
            @Override
            public boolean solid(int x, int y, int z, long acked) {
                assertTrue(++calls[0] < MAX_CALLS, "every block of a layer is looked up");
                return false;
            }

            @Override
            public boolean shapes() {
                return true;
            }
        };
        double r = 1.4e17;
        assertNull(WallGeometry.prove(eye(0.5, 64, 0.5), new double[]{-r, -r, -r, r, r, r},
                (e, part) -> WallGeometry.blockingPlane(e, part, counting, 0L), true, new WallGeometry.Scratch()));
    }

    /** Block lookups allowed per far position above (with the bound it needs a few thousand). */
    private static final int MAX_CALLS = 100_000;

    @Test
    void fullWallBetweenBlocks() {
        fill(2, 62, -3, 2, 68, 3);
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void wallOnTheOtherSideBlocks() {
        fill(-2, 62, -3, -2, 68, 3);
        assertEquals("x=-1 (-)", plane(eye(0.5, 64, 0.5), player(-2.5, 64, 0.5)));
    }

    @Test
    void aFoundPlaneHoldsUntilOneOfItsBlocksGoes() {
        fill(-2, 62, -3, -2, 68, 3);
        double[] eye = eye(0.5, 64, 0.5);
        double[] target = player(-2.5, 64, 0.5);
        long p = WallGeometry.blockingPlane(eye, target, view, 0L);
        assertTrue(WallGeometry.holds(eye, target, p, view, 0L));
        solid.remove(key(-2, 65, 0));
        assertFalse(WallGeometry.holds(eye, target, p, view, 0L));
    }

    @Test
    void oneMissingBlockOnTheLineOfSightOpensTheWall() {
        fill(2, 62, -3, 2, 68, 3);
        solid.remove(key(2, 65, 0));
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void blocksAwayFromTheLineOfSightDoNotMatter() {
        fill(2, 64, 0, 2, 65, 0);
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void wallBehindTheTargetDoesNotBlock() {
        fill(5, 62, -3, 5, 68, 3);
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void floorBetweenBlocks() {
        fill(-3, 67, -3, 3, 67, 3);
        assertEquals("y=68 (-)", plane(eye(0.5, 69, 0.5), player(0.5, 64, 0.5)));
    }

    @Test
    void eyeInsideTheWallBlockIsNotProven() {
        // The player's eye is in the wall's own layer (standing against it with the position uncertain).
        fill(2, 62, -3, 2, 68, 3);
        double[] eye = {1.95, 65.6, 0.4, 2.05, 65.7, 0.6};
        assertEquals("none", plane(eye, player(3.5, 64, 0.5)));
    }

    @Test
    void diagonalWallIsNotProven() {
        // A staircase of single blocks across the line of sight: it blocks, but no one layer of it covers every line,
        // so nothing is proven (a missed detection, never a false flag).
        for (int i = -3; i <= 7; i++) {
            fill(i, 62, 4 - i, i, 68, 4 - i);
        }
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 3.5)));
    }

    @Test
    void targetReachingInFrontOfTheWallIsNotProven() {
        fill(2, 62, -3, 2, 68, 3);
        // Right behind a one block thick wall: the grown box starts at x 2.9, beyond the plane x = 2.
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.3, 64, 0.5)));
        // A box that reaches in front of the plane is not behind the wall.
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(2.3, 64, 0.5)));
    }

    @Test
    void hugeCrossingAreasAreNotProven() {
        fill(1, 0, -40, 1, 127, 40);
        double[] wide = {2.0, 40.0, -30.0, 30.0, 90.0, 30.0};
        assertEquals("none", plane(eye(0.5, 64, 0.5), wide));
    }

    @Test
    void maxDistanceIsBetweenTheFarthestCorners() {
        double[] a = {0, 0, 0, 1, 1, 1};
        double[] b = {3, 0, 0, 4, 1, 1};
        assertEquals(Math.sqrt(16 + 1 + 1), WallGeometry.maxDistance(a, b), 1e-12);
        assertEquals(Math.sqrt(16 + 1 + 1), WallGeometry.maxDistance(b, a), 1e-12);
    }

    private WallGeometry.Proof prove(double[] eye, double[] target) {
        return WallGeometry.prove(eye, target, (e, part) -> WallGeometry.blockingPlane(e, part, view, 0L), true,
                new WallGeometry.Scratch());
    }

    @Test
    void cornerAroundTheTargetIsProven() {
        // The target stands in the corner of a room; the attacker looks at the corner from outside.
        fill(2, 62, -3, 2, 68, 2);
        fill(-3, 62, 2, 2, 68, 2);
        assertNotNull(prove(eye(0.5, 64, -1.5), player(3.5, 64, 3.5)));
        assertNotNull(prove(eye(-1.5, 64, 0.5), player(3.5, 64, 3.5)));
    }

    @Test
    void aRealGapStaysUnproven() {
        for (int i = -3; i <= 7; i++) {
            fill(i, 62, 4 - i, i, 68, 4 - i);
        }
        // A hole in the staircase right on the line of sight.
        solid.remove(key(2, 65, 2));
        solid.remove(key(2, 64, 2));
        assertNull(prove(eye(0.5, 64, 0.5), player(3.5, 64, 3.5)));
    }

    /**
     * Soundness: on random rubble between the players, every proof found must hold for sampled lines of sight (each
     * line from an eye point to where it enters the target box enters a solid block first).
     */
    @Test
    void randomRubbleProofsHoldForSampledLines() {
        Random random = new Random(189L);
        int proven = 0;
        int onlyByParts = 0;
        for (int round = 0; round < 1500; round++) {
            solid.clear();
            double density = 0.3D + random.nextDouble() * 0.7D;
            for (int x = 1; x <= 3; x++) {
                for (int y = 62; y <= 68; y++) {
                    for (int z = -3; z <= 5; z++) {
                        if (random.nextDouble() < density) {
                            solid.add(key(x, y, z));
                        }
                    }
                }
            }
            double[] eye = eye(0.5 + random.nextDouble() * 0.4D, 64, 0.5 + random.nextDouble() * 0.4D);
            // From touching the rubble (the grown box reaching 0.2 into its last layer) to well behind it.
            double[] target = player(4.2 + random.nextDouble() * 1.3D, 63.5D + random.nextDouble(),
                    -1.0D + random.nextDouble() * 3.0D);
            WallGeometry.Proof proof = prove(eye, target);
            if (proof == null) {
                continue;
            }
            proven++;
            if (WallGeometry.blockingPlane(eye, target, view, 0L) == WallGeometry.NONE) {
                onlyByParts++;
            }
            for (int sample = 0; sample < 400; sample++) {
                double[] e = new double[3];
                double[] p = new double[3];
                for (int a = 0; a < 3; a++) {
                    double u = sample < 64 ? ((sample >> a) & 1) : random.nextDouble();
                    double v = sample < 64 ? ((sample >> (a + 3)) & 1) : random.nextDouble();
                    e[a] = eye[a] + u * (eye[a + 3] - eye[a]);
                    p[a] = target[a] + v * (target[a + 3] - target[a]);
                }
                double entry = entry(e, p, target);
                assertTrue(blockBefore(e, p, entry), "round " + round + " sample " + sample);
            }
        }
        System.out.println("rubble: proven " + proven + ", only by parts " + onlyByParts);
        assertTrue(proven > 100, "proven " + proven);
        assertTrue(onlyByParts > 0, "parts never needed");
    }

    /** Ray parameter (0..1 along e to p) where the line enters {@code box}. */
    private static double entry(double[] e, double[] p, double[] box) {
        double t0 = 0.0D;
        for (int a = 0; a < 3; a++) {
            double d = p[a] - e[a];
            if (d != 0.0D) {
                double ta = ((d > 0 ? box[a] : box[a + 3]) - e[a]) / d;
                t0 = Math.max(t0, ta);
            }
        }
        return t0;
    }

    /** True if the line from e to p enters a solid block before parameter {@code limit}. */
    private boolean blockBefore(double[] e, double[] p, double limit) {
        List<int[]> blocks = new ArrayList<>();
        for (Long k : solid) {
            blocks.add(new int[]{(int) (k >> 42 << 43 >> 43), (int) ((k >> 21 & 0x1FFFFF) << 43 >> 43),
                    (int) ((k & 0x1FFFFF) << 43 >> 43)});
        }
        for (int[] b : blocks) {
            double t0 = 0.0D;
            double t1 = limit;
            boolean hit = true;
            for (int a = 0; a < 3 && hit; a++) {
                double d = p[a] - e[a];
                if (d == 0.0D) {
                    hit = e[a] >= b[a] && e[a] <= b[a] + 1;
                } else {
                    double ta = (b[a] - e[a]) / d;
                    double tb = (b[a] + 1 - e[a]) / d;
                    t0 = Math.max(t0, Math.min(ta, tb));
                    t1 = Math.min(t1, Math.max(ta, tb));
                    hit = t0 <= t1;
                }
            }
            if (hit && t0 < limit) {
                return true;
            }
        }
        return false;
    }

    @Test
    void lineOfSightPastAWallCornerIsProvenWithADeepPlane() {
        // The owner's test wall (2026-10-26): stone x -26..-24 at z = -1 and x = -25 at z = 0, y 60..62, on a floor. The
        // attacker looks past the wall's west corner; the lines that pass just outside the corner enter it through
        // its west face, and the target's grown box reaches 0.09 into the wall's layer.
        fill(-26, 60, -1, -24, 62, -1);
        fill(-25, 60, 0, -25, 62, 0);
        fill(-30, 55, -5, -20, 59, 5);
        double[] eye = eye(-26.505, 60, 0.589);
        double[] target = player(-24.3125, 60, -1.3125);
        // The near face z = 0 misses the corner; inside the layer every line is in stone.
        assertEquals("z=0 (-) deep", plane(eye, target));
        WallGeometry.Proof proof = prove(eye, target);
        assertNotNull(proof);
        assertTrue(WallGeometry.holds(eye, proof, view, 0L));
        // Without the corner block the line past it is open.
        solid.remove(key(-26, 61, -1));
        assertNull(prove(eye, target));
    }
}
