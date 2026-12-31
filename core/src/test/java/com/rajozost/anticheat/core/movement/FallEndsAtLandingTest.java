package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client lands on a block that is gone on the server (dug by another player): its fall ends there all the same, and how
 * far it has fallen decides whether an edge holds it when it sneaks in the air.
 */
class FallEndsAtLandingTest {

    private static final int TICKS = 3000;
    /** After such a landing, which fails: the motion is learned from what the client sends. */
    private static final int SETTLES = 3;
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
            Protocols.V1_21_11, Protocols.V26_4};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        TABLE = b.build();
    }

    /** Ground with blocks on it, or none of either. */
    private static BlockStates world(int protocol, long seed, boolean gone) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                long at = (x * 73_856_093L ^ z * 83_492_791L ^ seed) * 0x9E3779B97F4A7C15L >>> 48;
                return !gone && (y < 0 || y == 0 && at % 3 == 0) ? BlockTable.FIRST : 0;
            }

            @Override
            public BlockTable table() {
                return TABLE;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged and failed, but for the landings on a block that is gone and the first ones behind them. */
    private static int[] run(int protocol, long seed) {
        BlockStates there = world(protocol, seed, false);
        BlockStates gone = world(protocol, seed, true);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 2.0D;
        client.z = 8.5D;
        client.own = new OwnTraits();
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.own = client.own;
        t.protocol = protocol;
        t.exact = true;
        int[] o = new int[2];
        int since = 0;
        for (int i = 0; i < TICKS; i++) {
            client.sneaking = r.nextInt(8) == 0 != client.sneaking;
            client.yaw += (float) (r.nextGaussian() * 20.0D);
            boolean air = !client.onGround;
            client.tick(there, 1, 0, r.nextInt(3) > 0, false);
            client.endPose(there);
            client.crouched = client.sneaking;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.sneaking = client.sneaking;
            t.onGround = client.onGround;
            boolean dug = i > 20 && air && client.onGround && r.nextInt(4) == 0;
            since = dug ? 0 : since + 1;
            predictor.tick(dug ? gone : there, t);
            if (i > 20 && since > SETTLES && predictor.judged()) {
                o[0]++;
                o[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return o;
    }

    @Test
    void anEdgeStillHoldsBehindIt() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 20; seed++) {
                int[] o = run(protocol, seed);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed of " + o[0]);
                assertTrue(o[0] > TICKS / 2, name + ": judged " + o[0]);
            }
        }
    }
}
