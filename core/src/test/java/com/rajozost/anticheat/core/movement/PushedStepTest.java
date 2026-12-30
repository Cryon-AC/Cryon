package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client that steps from honey up a whole block (its step height attribute) while others push it: only the push it
 * had, known to within a slack, tells whether it met the block, and then it is more than a block higher.
 */
class PushedStepTest {

    private static final int TICKS = 1500;
    private static final double SLACK = 0.05D;
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] LOW = {0, 0, 0, 1, 0.9375D, 1};
    private static final BlockTable TABLE;
    private static final int STONE = BlockTable.FIRST;
    private static final int HONEY = BlockTable.FIRST + 1;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(LOW, CUBE, 0.6F, 0.4F, 0.5F, 0, BlockTable.MOTION);
        TABLE = b.build();
    }

    /** Stones on honey, one in nine cells. */
    private static BlockStates world(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? HONEY : y == 0 && Math.floorMod(x, 3) == 0 && Math.floorMod(z, 3) == 0 ? STONE : 0;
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

    /** Ticks judged, those that failed, and steps. */
    private static int[] run(int protocol, long seed) {
        BlockStates w = world(protocol);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 1.5D;
        client.z = 1.5D;
        client.y = -0.0625D;
        client.onGround = true;
        client.own = new OwnTraits();
        client.own.stepHeight = 1.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.own = client.own;
        int[] told = new int[3];
        int forward = 1;
        for (int i = 0; i < TICKS; i++) {
            forward = r.nextInt(10) == 0 ? r.nextInt(3) - 1 : forward;
            t.pushSlack = r.nextInt(6) == 0 ? SLACK : 0.0D;
            client.motionX += (r.nextDouble() - 0.5D) * t.pushSlack;
            client.motionZ += (r.nextDouble() - 0.5D) * t.pushSlack;
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            double y = client.y;
            client.tick(w, forward, 0, false, false);
            client.poses.endPose(w);
            told[2] += client.y > y + 1.0D ? 1 : 0;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                told[0]++;
                told[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return told;
    }

    @Test
    void aStepAsHighAsItsOwn() {
        for (int protocol : new int[] {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11}) {
            for (long seed = 1; seed <= 20; seed++) {
                int[] o = run(protocol, seed);
                String name = protocol + " seed " + seed + ": judged, failed, steps " + Arrays.toString(o);
                assertEquals(0, o[1], name);
                assertTrue(o[0] > TICKS * 0.7D && o[2] > 10, name);
            }
        }
    }
}
