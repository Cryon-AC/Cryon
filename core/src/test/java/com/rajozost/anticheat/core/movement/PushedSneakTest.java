package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client whose shift key the server is told late, while others push it: the slack of a push hides whether it sneaked,
 * which shows once it is a standing one's head that meets the roof, or a crouching one's eyes that were in the water.
 */
class PushedSneakTest {

    private static final int TICKS = 600;
    /** The server hears of the shift key this many ticks late. */
    private static final int LATE = 5;
    private static final int[] RELEASES = {Protocols.V1_18_2, Protocols.V1_20_5, Protocols.V1_21};
    /** How well a push is known, about what two players beside each other leave open. */
    private static final double SLACK = 0.05D;
    private static final int STONE = 1 << 4;
    private static final int WATER = 9 << 4;

    /** A room of three blocks: a standing client's jump ends at its roof, a crouching one's just under it. */
    private static int room(int y) {
        return y < 0 || y >= 3 ? STONE : 0;
    }

    /** Water of two blocks, where the eyes of who bobs in it are under the surface as long as it ducks. */
    private static int pool(int y) {
        return y < 0 ? STONE : y < 2 ? WATER : 0;
    }

    private static BlockStates world(int protocol, boolean water) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return water ? pool(y) : room(y);
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged, and those that failed. */
    private static int[] run(int protocol, boolean water, long seed) {
        BlockStates w = world(protocol, water);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 0.0D;
        client.z = 8.5D;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        boolean[] sneaked = new boolean[TICKS + LATE];
        boolean sprint = false;
        boolean jump = false;
        int forward = 0;
        int pushed = 0;
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            if (r.nextInt(10) == 0) {
                sneaked[i + LATE] = !sneaked[i + LATE - 1];
                sprint = (water || !sneaked[i + LATE]) && r.nextInt(4) != 0;
                forward = sprint ? 1 : r.nextInt(3) - 1;
            } else {
                sneaked[i + LATE] = sneaked[i + LATE - 1];
            }
            jump = r.nextInt(5) == 0 ? !jump : jump;
            pushed = pushed > 0 ? pushed - 1 : r.nextInt(12) == 0 ? 15 : 0;
            t.pushSlack = pushed > 0 ? SLACK : 0.0D;
            t.pushX = 0.0D;
            t.pushZ = 0.0D;
            if (pushed > 0) {
                client.motionX += (r.nextDouble() - 0.5D) * SLACK;
                client.motionZ += (r.nextDouble() - 0.5D) * SLACK;
            }
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 40.0F * (float) Math.sin(i * 0.04D);
            client.crouched = client.sneaking;
            client.sneaking = sneaked[i + LATE];
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.tick(w, forward, 0, jump, false);
            client.poses.endPose(w);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            t.sneaking = sneaked[i];
            t.sneakEither = true;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    private static void failNothing(boolean water) {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 20; seed++) {
                int[] o = run(protocol, water, seed);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed");
                assertTrue(o[0] > TICKS * 0.4D, name + ": judged " + o[0]);
            }
        }
    }

    @Test
    void aRoofTellsWhetherItStood() {
        failNothing(false);
    }

    @Test
    void theEyesInTheWaterBeganASwim() {
        failNothing(true);
    }
}
