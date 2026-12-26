package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Blocks change around the player, each side of x = 0 in a packet of its own, and in the tick they arrive neither side is
 * known to be the old blocks or the new ones: water, ladders, cobwebs, slabs and stone the client meets or has just lost.
 */
class EitherBlocksTest {

    private static final int[] KINDS = {0, 0, 9 << 4, 65 << 4 | 2, 30 << 4, 44 << 4, 85 << 4};

    /** Slime below 0, stone walls 4 blocks out, and in every side two heights of one block each. */
    private static final class World implements BlockStates {
        final int[] now = new int[4];
        final int[] before = new int[4];
        /** Bit per side: this tick it may be as before. */
        int open;

        /** The cell's height and side, or -1. */
        int cell(int x, int y, int z) {
            return x < -3 || x > 2 || z < -3 || z > 2 || y < 0 || y > 1 ? -1 : (x < 0 ? 0 : 1) | y << 1;
        }

        @Override
        public int state(int x, int y, int z) {
            int c = cell(x, y, z);
            if (c < 0) {
                return y < 0 ? 165 << 4 : x < -3 || x > 2 || z < -3 || z > 2 ? 1 << 4 : 0;
            }
            int a = before[c];
            int b = now[c];
            return (open >> (c & 1) & 1) == 0 || a == b ? b : b == 0 ? a | OR_AIR : a | OR_STATE | b << 16;
        }

        @Override
        public long decidedBy(int x, int y, int z) {
            return x < 0 ? 1L : 2L;
        }
    }

    private long judged;
    private long failed;

    private void run(int seed) {
        Random random = new Random(seed * 1_000_000_007L);
        World client = new World();
        World seen = new World();
        PlayerPhysics p = new PlayerPhysics();
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        p.place(0.5D, 0.0D, 0.5D);
        p.onGround = true;
        int forward = 1;
        boolean jump = false;
        for (int i = 0; i < 400; i++) {
            seen.open = 0;
            if (random.nextInt(8) == 0) {
                System.arraycopy(seen.now, 0, seen.before, 0, 4);
                for (int c = 0; c < 4; c++) {
                    seen.now[c] = random.nextInt(3) == 0 ? seen.now[c] : KINDS[random.nextInt(KINDS.length)];
                }
                seen.open = 3;
            }
            for (int c = 0; c < 4; c++) {
                // Each side may still be on its way.
                client.now[c] = seen.now[c];
            }
            for (int side = 0; side < 2 && seen.open != 0; side++) {
                if (random.nextBoolean()) {
                    client.now[side] = seen.before[side];
                    client.now[side | 2] = seen.before[side | 2];
                }
            }
            if (random.nextInt(5) == 0) {
                forward = random.nextInt(3) - 1;
                jump = random.nextInt(3) == 0;
            }
            p.yaw = random.nextInt(4) == 0 ? random.nextFloat() * 360.0F : p.yaw;
            p.moveSpeed = 0.1F;
            p.tick(client, forward, 0, jump, false);
            p.endPose(client);
            double dx = p.x - t.x;
            double dy = p.y - t.y;
            double dz = p.z - t.z;
            t.protocol = Protocols.V1_8;
            t.exact = i == 0 || dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(t.protocol);
            if (t.exact) {
                t.x = p.x;
                t.y = p.y;
                t.z = p.z;
            }
            t.yaw = p.yaw;
            t.onGround = p.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(seen, t);
            if (predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    @Test
    void eitherSideMayBeOldOrNew() {
        for (int seed = 0; seed < 1000; seed++) {
            run(seed);
        }
        assertEquals(0L, failed, "of " + judged);
        assertTrue(judged > 80_000L, "judged " + judged);
    }

    /** The same flight over a stone floor, with a block beside it that the client digs in every tick, or stone there. */
    private static int hovering(boolean digs, boolean lands) {
        PlayerPhysics p = new PlayerPhysics();
        p.place(0.7D, 3.0D, 0.5D);
        int stone = 1 << 4;
        BlockStates client = (x, y, z) -> y < 0 || x == 1 && y == 3 && z == (int) Math.floor(p.z) ? stone : 0;
        BlockStates seen = (x, y, z) -> {
            int s = client.state(x, y, z);
            return digs && y == 3 && s != 0 ? s | BlockStates.OR_AIR : s;
        };
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = Protocols.V1_8;
        t.exact = true;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        int failed = 0;
        for (int i = 0; i < 400; i++) {
            if (lands && i % 11 > 7) {
                // Its own physics for some ticks, so that the prediction is right again.
                p.tick(client, 1, 0, false, false);
            } else {
                p.place(p.x, 3.0D, p.z + 0.2D);
            }
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            predictor.tick(seen, t);
            failed += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
        return failed;
    }

    @Test
    void aDugBlockBesideItHidesNoFlight() {
        for (boolean lands : new boolean[]{false, true}) {
            int plain = hovering(false, lands);
            int dug = hovering(true, lands);
            assertTrue(plain > 100 && dug > plain * 0.8D, "with a dug block " + dug + ", without " + plain);
        }
    }
}
