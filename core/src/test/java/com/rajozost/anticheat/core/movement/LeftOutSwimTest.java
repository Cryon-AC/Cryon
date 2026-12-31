package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A swimmer whose motion is not known, as after the pull of a rod. Whether it swims on or walks shows only later: a
 * position the client leaves out is near where either ends, one too far off is near neither, and a tick without the sprint
 * ends the swim but not what the eyes saw.
 */
class LeftOutSwimTest {

    private static final int TICKS = 3000;
    /** Release and seed of swimmers that were flagged. */
    private static final int[][] SWIMMERS = {
            {Protocols.V1_17_1, 7}, {Protocols.V1_17_1, 47}, {Protocols.V1_18_2, 50}, {Protocols.V1_21, 17},
            {Protocols.V1_21, 59}, {Protocols.V1_21_11, 19}, {Protocols.V1_21_11, 67}, {Protocols.V26_4, 50}};

    /** Water between walls two blocks apart. */
    private static BlockStates pool(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 || Math.floorMod(x, 3) == 0 && Math.floorMod(z, 4) != 0 ? 1 << 4 : y < 6 ? 9 << 4 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged and failed. */
    private static int[] run(int protocol, long seed) {
        BlockStates w = pool(protocol);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 1.5D;
        client.y = 3.0D;
        client.z = 1.5D;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        double omitted = Protocols.movementThreshold(protocol);
        int left = 0;
        int judged = 0;
        int failed = 0;
        boolean jump = false;
        for (int i = 0; i < TICKS; i++) {
            if (i > 20 && r.nextInt(40) == 0) {
                client.motionX += r.nextGaussian() * 0.3D;
                client.motionY += r.nextGaussian() * 0.1D;
                client.motionZ += r.nextGaussian() * 0.3D;
                predictor.forget();
            }
            client.airSprinting = client.sprinting;
            client.sprinting = r.nextInt(60) != 0 && (client.sprinting || r.nextInt(4) == 0);
            client.moveSpeed = client.sprinting ? (float) (0.1D * 1.3D) : 0.1F;
            jump = r.nextInt(15) == 0 != jump;
            client.yaw += r.nextInt(10) == 0 ? (float) (r.nextGaussian() * 60.0D) : 0.0F;
            client.pitch = r.nextInt(10) == 0 ? (float) (r.nextGaussian() * 20.0D) : client.pitch;
            client.tick(w, 1, 0, jump, false);
            client.poses.endPose(w);
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            t.exact = i == 0 || ++left >= 20 || dx * dx + dy * dy + dz * dz > omitted * omitted;
            if (t.exact) {
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                left = 0;
            }
            t.sprinting = client.sprinting;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    @Test
    void theSwimGoesOn() {
        for (int[] swimmer : SWIMMERS) {
            int[] o = run(swimmer[0], swimmer[1]);
            String name = swimmer[0] + " seed " + swimmer[1];
            assertEquals(0, o[1], name + ": failed of " + o[0]);
            assertTrue(o[0] > TICKS * 0.75D, name + ": judged " + o[0]);
        }
    }
}
