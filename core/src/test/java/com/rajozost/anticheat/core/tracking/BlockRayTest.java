package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockRayTest {

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] SLAB = {0, 0, 0, 1, 0.5, 1};
    /** A stair: two boxes. */
    private static final double[] STAIR = {0, 0, 0, 1, 0.5, 1, 0.5, 0.5, 0, 1, 1, 1};
    private static final BlockTable TABLE;
    private static final int STONE;
    private static final int[] STATES;
    private static final int WATER;
    private static final int FLOWING;
    private static final int UNSURE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] none = new double[0];
        STONE = b.add(CUBE, CUBE, 0.6F, 1F, 1F, 0, 0);
        WATER = b.add(none, none, 0.6F, 1F, 1F, 8, 0);
        FLOWING = b.add(none, none, 0.6F, 1F, 1F, 7, 0);
        UNSURE = b.add(none, none, 0.6F, 1F, 1F, 0, BlockTable.UNSURE);
        STATES = new int[] {0, 0, 0, 0, 0, STONE, b.add(SLAB, SLAB, 0.6F, 1F, 1F, 0, 0),
            b.add(STAIR, STAIR, 0.6F, 1F, 1F, 0, 0)};
        TABLE = b.build();
    }

    private final BlockRay ray = new BlockRay();

    private boolean cast(int state, boolean fluids, double x, double y, double z, double dx, double dy, double dz) {
        return ray.cast(TABLE, (cx, cy, cz) -> cx == 2 && cy == -1 && cz == 0 ? state : 0, fluids, x, y, z, dx, dy, dz);
    }

    private void assertHit(int face) {
        assertEquals("2 -1 0 side " + face, ray.x + " " + ray.y + " " + ray.z + " side " + ray.face);
    }

    @Test
    void theSideTheRayEntersBy() {
        assertTrue(cast(STONE, false, 0.5, -0.5, 0.5, 4, 0, 0));
        assertHit(4);
        assertTrue(cast(STONE, false, 5.5, -0.5, 0.5, -4, 0, 0));
        assertHit(5);
        assertTrue(cast(STONE, false, 2.5, 1.5, 0.5, 0, -4, 0));
        assertHit(1);
        assertTrue(cast(STONE, false, 2.5, -3.5, 0.5, 0, 4, 0));
        assertHit(0);
        assertTrue(cast(STONE, false, 2.5, -0.5, -1.5, 0, 0, 4));
        assertHit(2);
        assertTrue(cast(STONE, false, 2.5, -0.5, 3.5, 0, 0, -4));
        assertHit(3);
    }

    @Test
    void aRayEndsAtItsLength() {
        assertFalse(cast(STONE, false, 0.5, -0.5, 0.5, 1.49, 0, 0));
        assertTrue(cast(STONE, false, 0.5, -0.5, 0.5, 1.51, 0, 0));
    }

    @Test
    void anEyeInsideABlockHitsItAgainstTheLook() {
        assertTrue(cast(STONE, false, 2.5, -0.5, 0.5, 0.2, -3, 0.1));
        assertHit(1);
        assertTrue(cast(STONE, false, 2.5, -0.5, 0.5, 0.2, 0.1, -3));
        assertHit(3);
    }

    @Test
    void onlyBucketsStopAtASource() {
        assertFalse(cast(WATER, false, 2.5, 1.5, 0.5, 0, -4, 0));
        assertTrue(cast(WATER, true, 2.5, 1.5, 0.5, 0, -4, 0));
        assertHit(1);
        assertFalse(cast(WATER, true, 0.5, -0.05, 0.5, 4, 0, 0), "above its surface");
        assertFalse(cast(FLOWING, true, 2.5, 1.5, 0.5, 0, -4, 0));
    }

    @Test
    void nothingIsHitBehindAnUnknownBlock() {
        assertTrue(cast(UNSURE, false, 0.5, -0.5, 0.5, 4, 0, 0));
        assertHit(4);
        assertFalse(cast(BlockStates.UNKNOWN, false, 0.5, -0.5, 0.5, 4, 0, 0));
    }

    /** Against a walk along the ray in steps of 0.0005 blocks. */
    @Test
    void itFindsWhatAWalkAlongTheRayFinds() {
        Random random = new Random(4);
        int hits = 0;
        int n = 8;
        int[] world = new int[n * n * n];
        for (int k = 0; k < 4000; k++) {
            if (k % 50 == 0) {
                for (int i = 0; i < world.length; i++) {
                    world[i] = STATES[random.nextInt(STATES.length)];
                }
            }
            double[] e = {random.nextDouble() * 2 - 1, random.nextDouble() * 2 - 1, random.nextDouble() * 2 - 1};
            double[] d = {random.nextGaussian(), random.nextGaussian(), random.nextGaussian()};
            double scale = 3 / Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
            int steps = 6000;
            int[] found = null;
            int side = -1;
            double[] at = new double[3];
            double[] before = null;
            for (int i = 0; i <= steps && found == null; i++) {
                for (int a = 0; a < 3; a++) {
                    at[a] = e[a] + d[a] * scale * i / steps;
                }
                int[] cell = {(int) Math.floor(at[0]), (int) Math.floor(at[1]), (int) Math.floor(at[2])};
                double[] boxes = boxes(world, cell);
                for (int b = 0; b < boxes.length; b += 6) {
                    if (inside(boxes, b, cell, at)) {
                        found = cell;
                        side = before == null ? -1 : side(boxes, b, cell, before);
                    }
                }
                before = at.clone();
            }
            boolean hit = ray.cast(TABLE, (x, y, z) -> state(world, x, y, z), false, e[0], e[1], e[2], d[0] * scale,
                    d[1] * scale, d[2] * scale);
            if (found == null) {
                // The walk may step over a corner: then the ray only grazes the block.
                assertTrue(!hit || grazes(world, e, d, scale), "hit " + ray.x + " " + ray.y + " " + ray.z);
                continue;
            }
            assertTrue(hit);
            boolean same = ray.x == found[0] && ray.y == found[1] && ray.z == found[2];
            assertTrue(same || grazes(world, e, d, scale), "at " + k);
            if (same && side >= 0) {
                assertTrue(ray.face == side || grazes(world, e, d, scale), "side at " + k);
                hits++;
            }
        }
        assertTrue(hits > 2000, "hits " + hits);
    }

    /** True if the ray is inside the block it hit for less than three steps of the walk. */
    private boolean grazes(int[] world, double[] e, double[] d, double scale) {
        int[] cell = {ray.x, ray.y, ray.z};
        double[] boxes = boxes(world, cell);
        int inside = 0;
        for (int i = 0; i <= 60000; i++) {
            double[] at = new double[3];
            for (int a = 0; a < 3; a++) {
                at[a] = e[a] + d[a] * scale * i / 60000;
            }
            for (int b = 0; b < boxes.length; b += 6) {
                if (inside(boxes, b, cell, at)) {
                    inside++;
                }
            }
        }
        return inside < 30;
    }

    private static int state(int[] world, int x, int y, int z) {
        return world[((y + 4) * 8 + z + 4) * 8 + x + 4];
    }

    private static double[] boxes(int[] world, int[] cell) {
        int s = state(world, cell[0], cell[1], cell[2]);
        return s == 0 ? new double[0] : TABLE.outline(s);
    }

    private static boolean inside(double[] boxes, int b, int[] cell, double[] at) {
        for (int a = 0; a < 3; a++) {
            double v = at[a] - cell[a];
            if (v < boxes[b + a] || v > boxes[b + 3 + a]) {
                return false;
            }
        }
        return true;
    }

    /** The side a point just outside the box lies beyond, -1 if beyond two. */
    private static int side(double[] boxes, int b, int[] cell, double[] at) {
        int side = -1;
        for (int a = 0; a < 3; a++) {
            double v = at[a] - cell[a];
            if (v < boxes[b + a] || v > boxes[b + 3 + a]) {
                if (side >= 0) {
                    return -1;
                }
                side = (a == 0 ? 4 : a == 1 ? 0 : 2) + (v < boxes[b + a] ? 0 : 1);
            }
        }
        return side;
    }
}
