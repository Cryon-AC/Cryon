package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Up a ladder with the look exactly along the wall's axis: the keys that climb and those that do not end at the same
 * place, so a cheat's motion is never learned. Its height alone tells: a ladder lifts by 0.1176 a tick at most.
 */
class StraightClimbTest {

    /** Stone floor below y = 0 and a stone wall at x = 0, on it a ladder (z = 4) and a vine (z = 8) up to y = 40. */
    private static BlockStates column(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                if (y < 0 || x == 0 && y <= 40) {
                    return 1 << 4;
                }
                return x != 1 || y > 40 ? 0 : z == 4 ? 65 << 4 | 5 : z == 8 ? 106 << 4 | 2 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    private int judged;

    /** Failures of 200 ticks: climbs {@code times} as fast as vanilla; {@code random}: other keys now and then, else null. */
    private int failures(int protocol, double z, double times, Random random) {
        BlockStates w = column(protocol);
        PlayerPhysics client = new PlayerPhysics();
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        client.x = 1.6D;
        client.y = 0.0D;
        client.z = z;
        client.onGround = true;
        int failed = 0;
        judged = 0;
        int forward = 1;
        boolean sneak = false;
        for (int i = 0; i < 200; i++) {
            if (random != null && random.nextInt(6) == 0) {
                forward = random.nextInt(3) == 0 ? random.nextInt(2) - 1 : 1;
                sneak = random.nextInt(5) == 0;
            }
            double before = client.y;
            client.yaw = 90.0F;
            client.moveSpeed = 0.1F;
            client.crouched = client.sneaking;
            client.sneaking = sneak;
            client.tick(w, forward, 0, random != null && random.nextInt(9) == 0, false);
            client.endPose(w);
            if (client.y - before > 0.1D && client.y - before < 0.2D) {
                client.y = before + (client.y - before) * times;
            }
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            boolean moved = dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(protocol);
            t.protocol = protocol;
            t.exact = moved || i == 0;
            if (t.exact) {
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
            }
            t.yaw = 90.0F;
            t.sneaking = sneak;
            t.onGround = client.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(w, t);
            if (predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return failed;
    }

    @Test
    void aFasterClimbFails() {
        for (int protocol : new int[] {47, 340, 754, 767}) {
            for (double z : new double[] {4.5D, 8.5D}) {
                for (double times : new double[] {1.01D, 1.1D, 1.5D}) {
                    int failed = failures(protocol, z, times, null);
                    assertTrue(failed > 100, protocol + " z " + z + " x" + times + ": " + failed);
                }
            }
        }
    }

    @Test
    void aVanillaClimbDoesNot() {
        for (int protocol : new int[] {47, 340, 754, 767}) {
            for (double z : new double[] {4.5D, 8.5D}) {
                assertEquals(0, failures(protocol, z, 1.0D, null), protocol + " z " + z);
                for (int seed = 0; seed < 50; seed++) {
                    assertEquals(0, failures(protocol, z, 1.0D, new Random(seed)), protocol + " z " + z + " seed " + seed);
                }
            }
        }
    }
}
