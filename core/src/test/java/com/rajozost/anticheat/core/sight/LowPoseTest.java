package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.check.wall.ShapedWorld;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link LowPose}: a player at (0.5, 64, 0.5) on a floor of stone, among other blocks. */
class LowPoseTest {

    private final ShapedWorld world = new ShapedWorld();

    LowPoseTest() {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                world.set(x, 63, z, ShapedWorld.STONE);
            }
        }
    }

    private boolean low(double y) {
        return LowPose.possible(world, 0.5, y, 0.5, 0);
    }

    @Test
    void inTheOpenThePlayerStands() {
        assertFalse(low(64));
        assertFalse(low(65.2));
        // Beside a wall and under a ceiling two blocks high.
        world.set(1, 64, 0, ShapedWorld.STONE);
        world.set(1, 65, 0, ShapedWorld.STONE);
        world.set(0, 66, 0, ShapedWorld.STONE);
        assertFalse(low(64));
    }

    @Test
    void waterWithinABlockAllowsSwimming() {
        for (int id : new int[]{8, 9}) {
            world.set(1, 64, 0, id << 4 | 3);
            assertTrue(low(64));
            world.set(1, 64, 0, 0);
            world.set(0, 63, 1, id << 4);
            assertTrue(low(64));
            world.set(0, 63, 1, ShapedWorld.STONE);
            world.set(3, 64, 0, id << 4);
            assertFalse(low(64));
            world.set(3, 64, 0, 0);
        }
        // Lava does not carry a swimmer.
        world.set(0, 64, 0, 11 << 4);
        assertFalse(low(64));
    }

    @Test
    void aLowCeilingMakesThePlayerCrouchOrLie() {
        world.set(0, 65, 0, ShapedWorld.STONE);
        assertTrue(low(64));
        world.set(0, 65, 0, 44 << 4 | 8);
        assertTrue(low(64));
        // A raised trapdoor in the feet's own block, and a ceiling over a jump.
        world.set(0, 65, 0, 0);
        world.set(0, 64, 0, 96 << 4 | 8);
        assertTrue(low(64));
        world.set(0, 64, 0, 0);
        world.set(0, 66, 0, ShapedWorld.STONE);
        assertTrue(low(64.4));
    }

    @Test
    void plantsAndWhatThePlayerStandsOnLeaveRoom() {
        world.set(0, 64, 0, 31 << 4 | 1);
        world.set(0, 65, 0, 106 << 4);
        assertFalse(low(64));
        world.clear();
        world.set(0, 64, 0, 171 << 4);
        assertFalse(low(64.0625));
        world.set(0, 64, 0, 78 << 4 | 3);
        assertFalse(low(64.375));
        world.set(0, 64, 0, 44 << 4);
        assertFalse(low(64.5));
        // Snow in the block above the feet is in the way.
        world.set(0, 65, 0, 78 << 4 | 3);
        assertTrue(low(64.5));
    }

    @Test
    void blocksTheClientMayNotHaveHadLeaveBothPoses() {
        world.known = false;
        assertTrue(low(64));
        assertTrue(LowPose.possible((x, y, z, acked) -> false, 0.5, 64, 0.5, 0));
    }
}
