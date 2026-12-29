package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A swimmer among bubble columns whose server now and then teleports it and turns its motion, which nobody knows after
 * that: each column block its box touches lifts it, so what it is judged by depends on whether it swims on.
 */
class TurnedMotionTest {

    private static final int TICKS = 400;
    private static final int[] RELEASES = {Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_1,
        Protocols.V26_4};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] NONE = {};
    private static final BlockTable TABLE;
    private static final int STONE;
    private static final int WATER;
    private static final int BUBBLES;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        STONE = b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        WATER = b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, 0);
        BUBBLES = b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, BlockTable.Builder.kind(BlockTable.BUBBLES_UP));
        TABLE = b.build();
    }

    /** Deep water on stone, a third of it columns, for a client of {@code protocol}. */
    private static BlockStates pool(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? STONE : y >= 200 ? 0 : Math.floorMod(x * 7 + z * 3, 3) == 0 ? BUBBLES : WATER;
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

    /** Ticks judged and failed, and those judged within three of a teleport. */
    private static int[] run(int protocol, long seed) {
        BlockStates w = pool(protocol);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.place(8.5D, 60.0D, 8.5D);
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.itemUse = 2;
        int[] o = new int[3];
        int since = 0;
        boolean sprint = true;
        for (int i = 0; i < TICKS; i++) {
            t.reset = i > 20 && r.nextInt(12) == 0;
            since = t.reset ? 0 : since + 1;
            if (t.reset) {
                predictor.forget();
                turn(client, r);
                t.resetKeeps = 7;
                t.resetX = t.resetSentX = client.x;
                t.resetY = t.resetSentY = client.y;
                t.resetZ = t.resetSentZ = client.z;
            }
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 40.0F * (float) Math.sin(i * 0.1D);
            client.airSprinting = sprint;
            client.crouched = false;
            sprint = r.nextInt(20) != 0;
            client.sprinting = sprint;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.tick(w, 1, 0, r.nextInt(3) == 0, false);
            client.endPose(w);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                o[0]++;
                o[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
                o[2] += since <= 3 ? 1 : 0;
            }
        }
        return o;
    }

    private static void turn(PlayerPhysics p, Random r) {
        double by = r.nextDouble() * 2.0D * Math.PI;
        double x = p.motionX * Math.cos(by) - p.motionY * Math.sin(by);
        p.motionY = p.motionX * Math.sin(by) + p.motionY * Math.cos(by);
        p.motionX = x;
    }

    @Test
    void aSwimmerIsExplainedAfterIt() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 20; seed++) {
                int[] o = run(protocol, seed);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed");
                assertTrue(o[0] > TICKS / 2, name + ": judged " + o[0]);
                assertTrue(o[2] > 5, name + ": judged after a teleport " + o[2]);
            }
        }
    }
}
