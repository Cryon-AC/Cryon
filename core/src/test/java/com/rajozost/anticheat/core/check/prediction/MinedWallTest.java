package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.8.9 client walks along a wall while it mines the wall block in front of it (a tunnel). PredictionA judges on the
 * main thread a few ticks behind the client, so the server has often broken the block already: the ticks before the
 * client's FINISH must still be judged with the block there ({@link BlockSync#clientState}), as the client had it.
 * The world here is what the platform's world gives PredictionA: the server's state through {@link BlockSync}.
 */
class MinedWallTest {

    private static final long TICK = 50_000_000L;
    private static final long MS = 1_000_000L;
    private static final int STONE = 1 << 4;
    private static final int START = 2;
    private static final int FINISH = 10;
    private static final int TICKS = 24;

    /** Stone floor; a stone wall from z = 4, one block high; the mined block at (2, 0, 4) is air on the server. */
    private static int server(int x, int y, int z) {
        if (y < 0) {
            return STONE;
        }
        return z >= 4 && y == 0 && x != 2 ? STONE : 0;
    }

    @Test
    void ticksBeforeTheFinishAreJudgedWithTheBlock() {
        BlockSync sync = new BlockSync();
        sync.chunkLoaded(0, 0, 1, 0);
        long acked = 2;
        // The client's digs as they arrived (each before its tick's flying), and the server's air after the FINISH.
        sync.blockDug(2, 0, 4, false, true, STONE, 7, START * TICK - MS, acked);
        sync.blockDug(2, 0, 4, true, true, STONE, 7, FINISH * TICK - MS, acked);
        sync.blockSent(2, 0, 4, 0, 8, FINISH * TICK + 10 * MS, acked);
        long now = TICKS * TICK;
        long[] tickNanos = new long[1];
        BlockStates drained = (x, y, z) -> {
            int s = sync.clientState(x, y, z, server(x, y, z), null, 9, now, tickNanos[0]);
            return s < 0 ? BlockStates.UNKNOWN : s;
        };

        PlayerPhysics c = new PlayerPhysics();
        c.x = 2.301;
        c.y = 0.0;
        c.z = 4.0 - PlayerPhysics.HALF_WIDTH;
        c.onGround = true;
        MovementPredictor p = new MovementPredictor();
        ClientTick t = new ClientTick();
        float yaw = -10.0F; // into the wall (+z), sliding along it (+x)
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            int tick = i;
            BlockStates client = (x, y, z) -> x == 2 && y == 0 && z == 4 ? (tick < FINISH ? STONE : 0) : server(x, y, z);
            c.yaw = yaw;
            c.sprinting = false;
            c.airSprinting = false;
            c.sneaking = false;
            c.moveSpeed = 0.1F;
            c.jumpTicks = 0;
            c.tick(client, 1, 0, false, false);
            if (i == FINISH - 1) {
                assertTrue(c.x - PlayerPhysics.HALF_WIDTH > 2.0D && c.x + PlayerPhysics.HALF_WIDTH < 3.0D,
                        "in front of the mined block: " + c.x);
                assertEquals(4.0D - PlayerPhysics.HALF_WIDTH, c.z, 1.0E-9D, "against the wall");
            }
            t.unknown = false;
            t.reset = false;
            t.noJudge = c.uncertain;
            t.velocity = 0;
            t.exact = true;
            t.x = c.x;
            t.y = c.y;
            t.z = c.z;
            t.yaw = yaw;
            t.onGround = c.onGround;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            tickNanos[0] = i * TICK;
            p.tick(drained, t);
            if (p.judged()) {
                judged++;
                if (p.offset() > p.tolerance()) {
                    failed++;
                }
            }
        }
        assertTrue(c.z > 4.0D - PlayerPhysics.HALF_WIDTH + 0.1D, "walked into the mined block: " + c.z);
        assertTrue(judged > TICKS / 2, "judged " + judged);
        assertEquals(0, failed, "PredictionA");
    }
}
