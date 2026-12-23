package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.wall.BlockSync;

import org.junit.jupiter.api.Test;

/**
 * Clicks with snow layers on a wall ({@link BlockSync#snowClicked}) are no floor two blocks from it: walking there, in
 * the air or in the top layer of deep water, fails as it does without the clicks.
 */
class SnowLayerWalkTest {

    private static final long TICK = 50_000_000L;
    private static final int STONE = 1 << 4;
    private static final int WATER = 9 << 4;
    private static final int Y = 100;

    /**
     * Walks along the wall at x = 0, two blocks from it, off a real floor at z = 4 onto one that only it has; the judged
     * and the failed ticks.
     */
    private static int[] walk(int below, int at, boolean clicks) {
        BlockSync sync = new BlockSync();
        sync.clear(0);
        for (int z = -1; z < 4; z++) {
            sync.chunkLoaded(0, z, 0, 0);
        }
        long[] now = {0};
        long[] acked = {0};
        BlockSync.WorldStates world = (x, y, z) -> x == 0 ? STONE : z < 4 ? y < Y ? STONE : 0
                : y < Y ? below : y == Y ? at : 0;
        BlockStates seen = (x, y, z) -> sync.clientState(x, y, z, world.state(x, y, z), acked[0], now[0], now[0]);
        BlockStates cheat = (x, y, z) -> x == 0 || y == Y - 1 ? STONE : 0;
        PlayerPhysics p = new PlayerPhysics();
        p.x = 2.5D;
        p.y = Y;
        p.z = 0.5D;
        p.onGround = true;
        p.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        int[] out = new int[2];
        for (int i = 1; i <= 200; i++) {
            now[0] = (100 + i) * TICK;
            acked[0] = 8 + i;
            if (clicks) {
                int z = PlayerPhysics.floor(p.z);
                for (int to = z - 1; to <= z + 2; to++) {
                    sync.snowClicked(0, Y, to, 5, 10 + i, now[0] - 1, acked[0]);
                }
            }
            sync.reconcile(world);
            p.tick(cheat, 1, 0, false, false);
            t.exact = true;
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.onGround = p.onGround;
            predictor.tick(seen, t);
            if (predictor.judged()) {
                out[0]++;
                out[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        assertEquals(Y, p.y);
        assertTrue(p.z > 30.0D);
        return out;
    }

    @Test
    void inTheAir() {
        int[] with = walk(0, 0, true);
        int[] without = walk(0, 0, false);
        assertTrue(without[1] > 100, without[1] + " of " + without[0]);
        assertEquals(without[1], with[1]);
        assertEquals(without[0], with[0]);
    }

    @Test
    void inTheTopLayerOfDeepWater() {
        int[] with = walk(WATER, WATER, true);
        int[] without = walk(WATER, WATER, false);
        assertTrue(without[1] > 20, without[1] + " of " + without[0]);
        assertEquals(without[1], with[1]);
        assertEquals(without[0], with[0]);
    }
}
