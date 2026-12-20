package com.rajozost.anticheat.core.check.wall;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tables of {@link RayShapes}; Mojang's own ray trace checks them all in {@code RayShapeOracleTest}. */
class RayShapesTest {

    private static final int AIR = 0;
    private static final int STONE = 1 << 4;
    private static final int FENCE = 85 << 4;
    private static final int PANE = 102 << 4;
    private static final int WALL = 139 << 4;
    private static final int GLOWSTONE = 89 << 4;

    @Test
    void fullCubesAndLiquidsHaveNoShapeHere() {
        assertEquals(RayShapes.NONE, RayShapes.shape(STONE));
        assertEquals(RayShapes.NONE, RayShapes.shape(9 << 4));
        assertEquals(RayShapes.NONE, RayShapes.shape(AIR));
        assertFalse(RayShapes.shaped(1));
    }

    @Test
    void slabsAndStairs() {
        assertArrayEquals(new double[]{0, 0, 0, 1, 0.5, 1}, RayShapes.boxes(RayShapes.shape(44 << 4)));
        assertArrayEquals(new double[]{0, 0.5, 0, 1, 1, 1}, RayShapes.boxes(RayShapes.shape(44 << 4 | 8)));
        // Stairs facing east: the bottom half and the step's quarter on the east.
        assertArrayEquals(new double[]{0, 0, 0, 1, 0.5, 1, 0.5, 0.5, 0, 1, 1, 1},
                RayShapes.boxes(RayShapes.shape(53 << 4)));
        // Upside down, facing north.
        assertArrayEquals(new double[]{0, 0.5, 0, 1, 1, 1, 0, 0, 0, 1, 0.5, 0.5},
                RayShapes.boxes(RayShapes.shape(53 << 4 | 7)));
    }

    @Test
    void floatBoundsAreKeptInside() {
        double[] grass = RayShapes.boxes(RayShapes.shape(31 << 4 | 1));
        assertTrue(grass[0] > 0.1 && grass[0] < 0.1 + 1e-5);
        assertTrue(grass[3] < 0.9 && grass[3] > 0.9 - 1e-5);
        assertTrue(grass[4] < 0.8 && grass[4] > 0.8 - 1e-5);
    }

    @Test
    void fencesGrowOnlyTowardsCertainNeighbours() {
        int post = RayShapes.shape(FENCE);
        assertEquals(post, RayShapes.connected(FENCE, AIR, AIR, AIR, AIR));
        assertEquals(post, RayShapes.connected(FENCE, -1, -1, -1, -1));
        // North and south fences: a slab across the whole block along z.
        assertArrayEquals(new double[]{0.375, 0, 0, 0.625, 1, 1},
                RayShapes.boxes(RayShapes.connected(FENCE, FENCE, FENCE, AIR, -1)));
        // A nether brick fence does not join a wooden one; a gate and stone join both.
        assertEquals(post, RayShapes.connected(FENCE, 113 << 4, AIR, AIR, AIR));
        assertArrayEquals(new double[]{0, 0, 0.375, 1, 1, 0.625},
                RayShapes.boxes(RayShapes.connected(113 << 4, AIR, AIR, 107 << 4, STONE)));
    }

    @Test
    void panesNeedEveryNeighbourKnown() {
        // Alone, a pane's bounds fill the block.
        assertArrayEquals(new double[]{0, 0, 0, 1, 1, 1}, RayShapes.boxes(RayShapes.connected(PANE, AIR, AIR, AIR, AIR)));
        // One unknown neighbour: only the middle.
        assertEquals(RayShapes.shape(PANE), RayShapes.connected(PANE, AIR, AIR, AIR, -1));
        assertEquals(RayShapes.shape(PANE), RayShapes.connected(PANE, AIR, AIR, AIR, GLOWSTONE));
        // A straight row between glass and a pane.
        assertArrayEquals(new double[]{0, 0, 0.4375, 1, 1, 0.5625},
                RayShapes.boxes(RayShapes.connected(PANE, AIR, AIR, 20 << 4, PANE)));
        // Only west: from the west side to the middle.
        assertArrayEquals(new double[]{0, 0, 0.4375, 0.5625, 1, 0.5625},
                RayShapes.boxes(RayShapes.connected(PANE, AIR, AIR, STONE, AIR)));
    }

    @Test
    void cobblestoneWalls() {
        assertArrayEquals(new double[]{0.25, 0, 0.25, 0.75, 1, 0.75}, RayShapes.boxes(RayShapes.connected(WALL, AIR,
                AIR, AIR, AIR)));
        // A straight piece is lower and thinner.
        assertArrayEquals(new double[]{0.3125, 0, 0, 0.6875, 0.8125, 1},
                RayShapes.boxes(RayShapes.connected(WALL, WALL, WALL, AIR, AIR)));
        assertEquals(RayShapes.shape(WALL), RayShapes.connected(WALL, WALL, WALL, AIR, -1));
    }

    @Test
    void doorsNeedBothHalves() {
        int lower = 64 << 4;          // facing east, closed
        int upper = 64 << 4 | 8;
        assertArrayEquals(new double[]{0, 0, 0, 0.1875, 1, 1}, RayShapes.boxes(RayShapes.door(lower, upper)));
        assertEquals(RayShapes.door(lower, upper), RayShapes.door(upper, lower));
        assertEquals(RayShapes.NONE, RayShapes.door(lower, AIR));
        assertEquals(RayShapes.NONE, RayShapes.door(lower, 71 << 4 | 8));
        assertEquals(RayShapes.NONE, RayShapes.door(lower, lower));
        assertEquals(RayShapes.NONE, RayShapes.shape(lower));
        // Open: along the hinge side.
        assertNotEquals(RayShapes.door(lower | 4, upper), RayShapes.door(lower | 4, upper | 1));
    }

    @Test
    void coversNeedsEntryThroughTheNearFaceOnThePlanesAxis() {
        int slab = RayShapes.shape(44 << 4);
        // x plane through the slab (+x): the lower half of the block on y, all of z; near face x = 0.
        assertTrue(RayShapes.covers(slab, 0, true, 0.5, 0.1, 0.4, 0.0, 1.0, 0.0, 0.0));
        assertFalse(RayShapes.covers(slab, 0, true, 0.5, 0.1, 0.6, 0.0, 1.0, 0.0, 0.0));
        // Sloped lines may have come in through the top: the rectangle grows by 0.5 * slope back at x = 0.
        assertTrue(RayShapes.covers(slab, 0, true, 0.5, 0.1, 0.4, 0.0, 1.0, 0.2, 0.0));
        assertFalse(RayShapes.covers(slab, 0, true, 0.5, 0.1, 0.4, 0.0, 1.0, 0.3, 0.0));
        // At the near face itself the slope does not matter.
        assertTrue(RayShapes.covers(slab, 0, true, 0.0, 0.1, 0.4, 0.0, 1.0, 5.0, 5.0));
        // y planes: from above (-y) the near face is the top at 0.5; above it nothing is entered yet.
        assertTrue(RayShapes.covers(slab, 1, false, 0.5, 0, 1, 0, 1, 3.0, 3.0));
        assertFalse(RayShapes.covers(slab, 1, false, 0.75, 0, 1, 0, 1, 0.0, 0.0));
        assertTrue(RayShapes.covers(slab, 1, true, 0.25, 0, 1, 0, 1, 0.0, 0.0));
        assertFalse(RayShapes.covers(RayShapes.NONE, 0, true, 0.5, 0.4, 0.6, 0.4, 0.6, 0.0, 0.0));
    }

    @Test
    void depthsListEveryNearFaceInTravelOrder() {
        for (int axis = 0; axis < 3; axis++) {
            for (boolean positive : new boolean[]{true, false}) {
                int n = RayShapes.depths(axis, positive);
                assertTrue(n > 3 && n <= 64, "depths " + n);
                for (int i = 1; i < n; i++) {
                    double before = RayShapes.depth(axis, positive, i - 1);
                    double after = RayShapes.depth(axis, positive, i);
                    assertTrue(positive ? before < after : before > after);
                }
            }
        }
        // A fence post's near faces: x 0.375 going +x, 0.625 going -x.
        int post = RayShapes.connected(85 << 4, 0, 0, 0, 0);
        long plus = RayShapes.depthMask(post, 0, true);
        long minus = RayShapes.depthMask(post, 0, false);
        assertEquals(0.375, RayShapes.depth(0, true, Long.numberOfTrailingZeros(plus)), 0.0);
        assertEquals(0.625, RayShapes.depth(0, false, Long.numberOfTrailingZeros(minus)), 0.0);
    }
}
