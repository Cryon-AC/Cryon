package com.rajozost.anticheat.core.version;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a 1.13+ client can have had the swimming pose's 0.4 eye. The player stands at 0.5, 64, 0.5 on stone. */
class SwimPoseTest {

    private final Map<String, Integer> cells = new HashMap<>();

    private int at(int x, int y, int z) {
        Integer cell = cells.get(x + " " + y + " " + z);
        return cell != null ? cell : y < 64 ? SwimPose.SOLID : SwimPose.OPEN;
    }

    private boolean possible(double x, double y, double z) {
        return SwimPose.possible(x, y, z, this::at);
    }

    private SwimPoseTest with(int x, int y, int z, int cell) {
        cells.put(x + " " + y + " " + z, cell);
        return this;
    }

    @Test
    void nobodySwimsOnDryGround() {
        assertFalse(possible(0.5D, 64.0D, 0.5D));
        assertFalse(possible(-3.3D, 64.0D, -0.01D));
        assertFalse(possible(0.5D, 65.2D, 0.5D), "in a jump");
    }

    /** The client swam if it was in water when the tick before began, and it moves less than a block in it. */
    @Test
    void waterWithinATicksMoveMayHaveBeenSwumIn() {
        with(2, 64, 0, SwimPose.WATER);
        assertTrue(possible(1.0D, 64.0D, 0.5D));
        assertTrue(possible(0.71D, 64.0D, 0.5D));
        assertFalse(possible(0.69D, 64.0D, 0.5D), "its box was 1.01 away");
        assertTrue(possible(1.0D, 62.21D, 0.5D), "its head within a block below");
        assertTrue(possible(1.0D, 65.9D, 0.5D), "jumped out of it");
        assertFalse(possible(1.0D, 66.1D, 0.5D));
        assertTrue(possible(4.29D, 64.0D, 0.5D));
        assertFalse(possible(4.31D, 64.0D, 0.5D));
    }

    @Test
    void waterBelowTheFloorCounts() {
        with(0, 63, 0, SwimPose.WATER);
        assertTrue(possible(0.5D, 64.0D, 0.5D));
    }

    /** No room for a higher box: the client crawls. Walls beside the player and the floor leave room. */
    @Test
    void aCeilingOverTheFeetMeansCrawling() {
        with(1, 65, 0, SwimPose.SOLID);
        assertFalse(possible(0.5D, 64.0D, 0.5D), "a wall");
        assertFalse(possible(0.7D, 64.0D, 0.5D), "touching the wall");
        assertTrue(possible(0.72D, 64.0D, 0.5D), "over its box");
        with(0, 65, 0, SwimPose.SOLID);
        assertTrue(possible(0.5D, 64.0D, 0.5D));
        assertTrue(possible(0.5D, 64.5D, 0.5D), "on a slab");
        cells.clear();
        with(0, 66, 0, SwimPose.SOLID);
        assertFalse(possible(0.5D, 64.0D, 0.5D), "2 high");
        assertTrue(possible(0.5D, 64.5D, 0.5D), "1.5 high on a slab");
        assertFalse(possible(0.5D, 64.2D, 0.5D), "its head touches the ceiling");
    }

    /** The block the feet are in is no ceiling: a slab, a farmland, a chest the player stands on. */
    @Test
    void theBlockUnderTheFeetIsNoCeiling() {
        with(0, 64, 0, SwimPose.SOLID);
        assertFalse(possible(0.5D, 64.5D, 0.5D));
        assertFalse(possible(0.5D, 64.9375D, 0.5D));
        assertTrue(possible(0.5D, 64.0D, 0.5D), "in it from its floor");
    }

    @Test
    void anUnsureCellMayBeWater() {
        with(1, 65, 1, SwimPose.UNSURE);
        assertTrue(possible(0.5D, 64.0D, 0.5D));
    }

    /** Only the world's layers are asked for. */
    @Test
    void outsideTheWorldNothingIsRead() {
        int[] range = {Integer.MAX_VALUE, Integer.MIN_VALUE};
        SwimPose.Cells open = (x, y, z) -> {
            range[0] = Math.min(range[0], y);
            range[1] = Math.max(range[1], y);
            return SwimPose.OPEN;
        };
        assertFalse(SwimPose.possible(0.5D, -0.5D, 0.5D, open));
        assertFalse(SwimPose.possible(0.5D, 255.0D, 0.5D, open));
        assertEquals(0, range[0]);
        assertEquals(255, range[1]);
        assertFalse(SwimPose.possible(0.5D, -60.0D, 0.5D, open));
        assertFalse(SwimPose.possible(0.5D, 400.0D, 0.5D, open));
    }

    private int lowest(double x, double y, boolean maySwim, double slack) {
        return SwimPose.lowest(x, y, 0.5D, maySwim, slack, this::at);
    }

    /** 1.14+: 1.5 blocks are enough for the crouching box, water counts only for a client that may sprint. */
    @Test
    void theLowestPoseWithRoom() {
        assertEquals(SwimPose.OWN, lowest(0.5D, 64.0D, true, 0.03D));
        with(0, 66, 0, SwimPose.SOLID);
        assertEquals(SwimPose.OWN, lowest(0.5D, 64.0D, true, 0.03D), "2 high");
        assertEquals(SwimPose.CROUCHED, lowest(0.5D, 64.25D, false, 0.0D), "1.75 high");
        assertEquals(SwimPose.CROUCHED, lowest(0.5D, 64.5D, false, 0.0D), "1.5 high");
        assertEquals(SwimPose.CROUCHED, lowest(0.5D, 64.5D, false, 0.03D), "its height is known on a floor");
        assertEquals(SwimPose.LYING, lowest(0.5D, 64.5625D, false, 0.0D));
        with(0, 66, 0, SwimPose.UNSURE);
        assertEquals(SwimPose.CROUCHED, lowest(0.5D, 64.5D, false, 0.0D));
        assertEquals(SwimPose.LYING, lowest(0.5D, 64.5D, true, 0.0D), "may be water");
        with(0, 66, 0, SwimPose.WATER);
        assertEquals(SwimPose.OWN, lowest(0.5D, 64.5D, false, 0.0D), "water is no ceiling");
        assertEquals(SwimPose.LYING, lowest(0.5D, 64.5D, true, 0.0D));
        with(0, 65, 0, SwimPose.SOLID);
        assertEquals(SwimPose.LYING, lowest(0.5D, 64.0D, false, 0.0D), "1 high");
    }

    /** A move the client left out may have taken its box under the block. */
    @Test
    void theSlackWidensTheBox() {
        with(1, 65, 0, SwimPose.SOLID);
        assertEquals(SwimPose.OWN, lowest(0.69D, 64.0D, false, 0.0D));
        assertEquals(SwimPose.LYING, lowest(0.69D, 64.0D, false, 0.03D));
        assertEquals(SwimPose.OWN, lowest(0.66D, 64.0D, false, 0.03D));
    }

    /** Beside a full wall the slack does not put the client under the wall's second block. */
    @Test
    void aFullWallIsNoCeiling() {
        with(1, 64, 0, SwimPose.FULL);
        with(1, 65, 0, SwimPose.FULL);
        assertEquals(SwimPose.OWN, lowest(0.7D, 64.0D, false, 0.03D), "touching the wall");
        assertEquals(SwimPose.OWN, lowest(0.7D, 64.42D, false, 0.03D), "in the air");
        assertEquals(SwimPose.OWN, lowest(0.7D, 63.98D, false, 0.03D), "landing");
        assertEquals(SwimPose.LYING, lowest(0.72D, 64.0D, false, 0.03D), "its box is in there: the blocks changed");
        with(1, 64, 0, SwimPose.SOLID);
        assertEquals(SwimPose.LYING, lowest(0.7D, 64.0D, false, 0.03D), "a part of a block may leave room");
        cells.clear();
        with(1, 63, 0, SwimPose.FULL);
        with(1, 65, 0, SwimPose.FULL);
        assertEquals(SwimPose.LYING, lowest(0.7D, 64.0D, false, 0.03D), "room for its feet there");
        assertEquals(SwimPose.LYING, lowest(0.7D, 63.98D, false, 0.03D), "a step up to that room");
    }

    /** Under a slab beside a wall: the slab decides. */
    @Test
    void underASlabBesideAWall() {
        with(1, 64, 0, SwimPose.FULL);
        with(1, 65, 0, SwimPose.FULL);
        with(0, 65, 0, SwimPose.SOLID);
        assertEquals(SwimPose.LYING, lowest(0.7D, 64.0D, false, 0.03D));
        assertEquals(SwimPose.LYING, lowest(0.7D, 64.0D, false, 0.0D));
        cells.clear();
        with(1, 65, 0, SwimPose.FULL);
        with(1, 66, 0, SwimPose.FULL);
        with(0, 66, 0, SwimPose.SOLID);
        assertEquals(SwimPose.CROUCHED, lowest(0.7D, 64.5D, false, 0.03D), "on a slab with 1.5 blocks of room");
    }
}
