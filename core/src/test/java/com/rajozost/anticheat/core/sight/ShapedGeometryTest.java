package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.check.wall.ShapedWorld;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WallD's geometry: proofs through blocks the 1.8.9 ray stops on that are not full cubes ({@link RayShapes}). */
class ShapedGeometryTest {

    /**
     * How far past a box's entry vanilla may stop the ray ({@code RayShapeOracleTest}); every line a proof covers must
     * enter a box at least this far before the target.
     */
    /** Vanilla's face skip ({@code 1E-7} squared delta) is 3.2E-4; the proofs keep 1E-3. */
    private static final double FACE_MOVE = 5.0e-4D;
    private static final double LATE = 1.0e-4D;

    private final ShapedWorld world = new ShapedWorld();
    private final BlockCache cache = new BlockCache();

    private static double[] eye(double x, double y, double z) {
        double e = 1.62D;
        return new double[]{x - 0.001, y + e - 0.001, z - 0.001, x + 0.001, y + e + 0.001, z + 0.001};
    }

    private static double[] player(double x, double y, double z) {
        return new double[]{x - 0.4, y - 0.1, z - 0.4, x + 0.4, y + 1.9, z + 0.4};
    }

    private BlockView shaped() {
        return cache.reset(world).shapes(true);
    }

    private WallGeometry.Proof prove(double[] eye, double[] target, BlockView view) {
        return WallGeometry.prove(eye, target, new BlockWalls(null, view, 0L), true,
                new WallGeometry.Scratch());
    }

    private void row(int x, int y0, int y1, int z0, int z1, int state) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                world.set(x, y, z, state);
            }
        }
    }

    @Test
    void aFenceRowHidesThePlayerBehindIt() {
        row(2, 64, 65, -3, 4, 85 << 4);
        assertNotEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
        // Full cubes only (WallA): nothing.
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), cache.reset(world)));
    }

    @Test
    void aSingleFencePostDoesNot() {
        world.set(2, 64, 0, 85 << 4);
        world.set(2, 65, 0, 85 << 4);
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    @Test
    void aGapInTheFenceRowShowsThePlayer() {
        row(2, 64, 65, -3, 4, 85 << 4);
        world.set(2, 64, 0, 0);
        world.set(2, 65, 0, 0);
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    @Test
    void aPaneWindowHidesThePlayer() {
        row(2, 64, 65, -3, 4, 102 << 4);
        // Stone at the row's ends, as in a window: the panes connect to it.
        world.set(2, 64, -4, ShapedWorld.STONE);
        world.set(2, 65, -4, ShapedWorld.STONE);
        assertNotEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    @Test
    void aPaneNextToABlockOfUnknownConnectionKeepsOnlyItsMiddle() {
        row(2, 64, 65, -3, 4, 102 << 4);
        // Glowstone: its connection is not in the tables, so the panes beside it shrink to the middle.
        world.set(2, 64, 1, 89 << 4);
        world.set(2, 65, 1, 89 << 4);
        int shape = world.shapeAt(2, 64, 0);
        assertEquals(RayShapes.shape(102 << 4), shape);
    }

    @Test
    void aClosedDoorHidesThePlayerAndAnOpenOneDoesNot() {
        world.set(2, 64, 0, 64 << 4);        // lower half, facing east, closed
        world.set(2, 65, 0, 64 << 4 | 8);    // upper half
        assertNotEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
        world.set(2, 64, 0, 64 << 4 | 4);    // open: the door stands along the block's edge
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    @Test
    void cobwebsAndTallGrass() {
        row(2, 64, 65, -3, 4, 30 << 4);
        assertNotEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
        world.clear();
        // Tall grass is 0.8 high with gaps between plants: the head shows.
        row(2, 64, 65, -3, 4, 31 << 4 | 1);
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    @Test
    void aBlockTheClientMayNotHaveHadIsNoWall() {
        row(2, 64, 65, -3, 4, 85 << 4);
        world.known = false;
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.5, 64, 0.5), shaped()));
    }

    /** Planes through shapes stay {@link WallGeometry#DEEP_GAP} before the target: nothing proven at the target. */
    @Test
    void aShapeTouchingTheTargetIsNotProven() {
        row(3, 64, 65, -3, 4, 85 << 4);
        // Target's grown box from x 2.95: the fence posts at x 3.375..3.625 lie inside it.
        assertEquals(null, prove(eye(0.5, 64, 0.5), player(3.35, 64, 0.5), shaped()));
    }

    private static final int[] RANDOM_STATES = {
            85 << 4, 85 << 4, 102 << 4, 102 << 4, 139 << 4, 44 << 4, 44 << 4 | 8, 53 << 4, 53 << 4 | 1, 53 << 4 | 2,
            53 << 4 | 3, 53 << 4 | 4, 53 << 4 | 6, 96 << 4, 96 << 4 | 4, 96 << 4 | 13, 30 << 4, 31 << 4 | 1,
            107 << 4, 107 << 4 | 1, 78 << 4 | 3, 65 << 4 | 2, 65 << 4 | 5, 54 << 4 | 2, 63 << 4, 171 << 4, 81 << 4,
            26 << 4, 88 << 4, 145 << 4 | 1, 92 << 4 | 2, 175 << 4, 160 << 4 | 5, 113 << 4, 188 << 4, 65 << 4 | 3,
            ShapedWorld.STONE, 89 << 4, 20 << 4};

    /**
     * Random rubble of shaped blocks and stone: every rotation-free proof is checked with 400 sampled lines (the eye
     * box's and the target's corners, then random points), each of which must enter a stone cube or a shape's box at
     * least {@link #LATE} before it enters the target.
     */
    @Test
    void randomShapedRubbleProofsHoldForSampledLines() {
        Random random = new Random(1889L);
        int proven = 0;
        int byShapedPlane = 0;
        for (int round = 0; round < 1500; round++) {
            world.clear();
            double density = 0.4D + random.nextDouble() * 0.6D;
            for (int x = 1; x <= 3; x++) {
                for (int y = 62; y <= 68; y++) {
                    for (int z = -3; z <= 5; z++) {
                        if (random.nextDouble() < density) {
                            world.set(x, y, z, RANDOM_STATES[random.nextInt(RANDOM_STATES.length)]);
                        }
                    }
                }
            }
            double[] eye = eye(0.5 + random.nextDouble() * 0.4D, 64, 0.5 + random.nextDouble() * 0.4D);
            double[] target = player(4.2 + random.nextDouble() * 1.3D, 63.5D + random.nextDouble(),
                    -1.0D + random.nextDouble() * 3.0D);
            WallGeometry.Proof proof = prove(eye, target, shaped());
            if (proof == null) {
                continue;
            }
            proven++;
            for (int i = 0; i < proof.size; i++) {
                if (BlockWalls.kind(proof.codes[i]) == BlockWalls.SHAPED) {
                    byShapedPlane++;
                    break;
                }
            }
            List<double[]> boxes = world.boxes();
            for (int sample = 0; sample < 400; sample++) {
                double[] e = new double[3];
                double[] p = new double[3];
                for (int a = 0; a < 3; a++) {
                    double u = sample < 64 ? ((sample >> a) & 1) : random.nextDouble();
                    double v = sample < 64 ? ((sample >> (a + 3)) & 1) : random.nextDouble();
                    e[a] = eye[a] + u * (eye[a + 3] - eye[a]);
                    p[a] = target[a] + v * (target[a + 3] - target[a]);
                }
                assertTrue(stoppedBefore(e, p, target, boxes), "round " + round + " sample " + sample);
                // The search's shortcut: a proven line is never clear.
                assertFalse(new BlockWalls(null, shaped(), 0L).clear(e[0], e[1], e[2], p[0], p[1], p[2]),
                        "round " + round + " sample " + sample);
            }
        }
        System.out.println("shaped rubble: proven " + proven + ", with a plane at a shape's near face " + byShapedPlane);
        assertTrue(proven > 100, "proven " + proven);
        assertTrue(byShapedPlane > 10, "shaped planes " + byShapedPlane);
    }

    /** The same along one look direction: every ray from the eye box that reaches the target is stopped first. */
    @Test
    void randomShapedRubbleBeamProofsHoldForSampledRays() {
        Random random = new Random(1890L);
        int proven = 0;
        for (int round = 0; round < 1500; round++) {
            world.clear();
            double density = 0.3D + random.nextDouble() * 0.5D;
            for (int x = 1; x <= 3; x++) {
                for (int y = 62; y <= 68; y++) {
                    for (int z = -3; z <= 5; z++) {
                        if (random.nextDouble() < density) {
                            world.set(x, y, z, RANDOM_STATES[random.nextInt(RANDOM_STATES.length)]);
                        }
                    }
                }
            }
            double[] eye = eye(0.5 + random.nextDouble() * 0.4D, 64, 0.5 + random.nextDouble() * 0.4D);
            double[] target = player(4.2 + random.nextDouble() * 1.3D, 63.5D + random.nextDouble(),
                    -1.0D + random.nextDouble() * 3.0D);
            // Aim at a random point of the target.
            double[] dir = new double[3];
            double n = 0;
            for (int a = 0; a < 3; a++) {
                double to = target[a] + random.nextDouble() * (target[a + 3] - target[a]);
                dir[a] = to - (eye[a] + eye[a + 3]) * 0.5;
                n += dir[a] * dir[a];
            }
            n = Math.sqrt(n);
            for (int a = 0; a < 3; a++) {
                dir[a] /= n;
            }
            BlockView view = shaped();
            WallGeometry.Proof proof = WallGeometry.prove(eye, target,
                    new BlockWalls(dir, view, 0L), true, new WallGeometry.Scratch());
            if (proof == null) {
                continue;
            }
            proven++;
            List<double[]> boxes = world.boxes();
            for (int sample = 0; sample < 300; sample++) {
                double[] e = new double[3];
                double[] p = new double[3];
                for (int a = 0; a < 3; a++) {
                    double u = sample < 8 ? ((sample >> a) & 1) : random.nextDouble();
                    e[a] = eye[a] + u * (eye[a + 3] - eye[a]);
                    p[a] = e[a] + dir[a] * 8.0D;
                }
                double t = ShapedWorld.entry(e, p, target);
                if (Double.isNaN(t)) {
                    continue;
                }
                assertTrue(stoppedBefore(e, p, target, boxes), "round " + round + " sample " + sample);
                assertFalse(new BlockWalls(null, view, 0L).clear(e[0], e[1], e[2], e[0] + (p[0] - e[0]) * t, e[1] + (p[1] - e[1]) * t,
                        e[2] + (p[2] - e[2]) * t), "round " + round + " sample " + sample);
            }
        }
        System.out.println("shaped rubble along the look: proven " + proven);
        assertTrue(proven > 50, "proven " + proven);
    }

    /**
     * True if the segment e-p enters one of {@code boxes} at least {@link #LATE} before it enters {@code target},
     * through a face whose axis it still moves along by {@link #FACE_MOVE} before the target (vanilla skips a face the
     * ray barely moves along, {@code RayShapeOracleTest}).
     */
    private static boolean stoppedBefore(double[] e, double[] p, double[] target, List<double[]> boxes) {
        double len = Math.sqrt((p[0] - e[0]) * (p[0] - e[0]) + (p[1] - e[1]) * (p[1] - e[1])
                + (p[2] - e[2]) * (p[2] - e[2]));
        double limit = ShapedWorld.entry(e, p, target);
        if (Double.isNaN(limit)) {
            limit = 1.0D;
        }
        for (double[] b : boxes) {
            double t0 = 0.0D;
            double t1 = 1.0D;
            int face = -1;
            for (int a = 0; a < 3 && t0 <= t1; a++) {
                double d = p[a] - e[a];
                if (d == 0.0D) {
                    if (e[a] < b[a] || e[a] > b[a + 3]) {
                        t0 = 2.0D;
                    }
                    continue;
                }
                double ta = (b[a] - e[a]) / d;
                double tb = (b[a + 3] - e[a]) / d;
                if (Math.min(ta, tb) > t0) {
                    t0 = Math.min(ta, tb);
                    face = a;
                }
                t1 = Math.min(t1, Math.max(ta, tb));
            }
            if (t0 <= t1 && face >= 0 && t0 + LATE / len <= limit
                    && Math.abs(p[face] - e[face]) * (limit - t0) >= FACE_MOVE) {
                return true;
            }
        }
        return false;
    }
}
