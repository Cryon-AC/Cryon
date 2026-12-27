package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A jump from a standstill against a wall: where in the slack it began is not known, but its height is, tick for tick.
 * Slime only throws up what falls onto it, so a wall of it hides no more than one of stone.
 */
class SlimeWallTest {

    private static final int STONE = 1 << 4;
    private static final int SLIME = 165 << 4;

    /** Floor below y = 0 and a wall at x = 0 up to y = 10. */
    private static BlockStates room(int floor, int wall) {
        return (x, y, z) -> y < 0 ? floor : x == 0 && y <= 10 ? wall : 0;
    }

    /** Failures of ten jumps from a stand at the wall; the tick after each rises by {@code second} (below 0: vanilla). */
    private static int failures(BlockStates w, double second) {
        PlayerPhysics client = new PlayerPhysics();
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        client.x = 1.0D + PlayerPhysics.HALF_WIDTH;
        client.z = 0.5D;
        client.onGround = true;
        int failed = 0;
        for (int i = 0; i < 500; i++) {
            int phase = i % 50;
            double before = client.y;
            client.yaw = 90.0F;
            client.moveSpeed = 0.1F;
            client.tick(w, phase > 20 && phase < 28 ? 1 : 0, 0, phase == 21, false);
            client.endPose(w);
            if (phase == 22 && second >= 0.0D) {
                client.y = before + second;
                client.motionY = (second - 0.08D) * 0.98D;
            }
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            t.exact = i % 20 == 0 || dx * dx + dy * dy + dz * dz > 9.0E-4D;
            if (t.exact) {
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
            }
            t.yaw = 90.0F;
            t.onGround = client.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(w, t);
            failed += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
        return failed;
    }

    @Test
    void aRiseOfItsOwnSpeedFailsAtAnyWall() {
        for (int wall : new int[] {STONE, SLIME}) {
            for (double second : new double[] {0.2D, 0.3D, 0.36D}) {
                int failed = failures(room(STONE, wall), second);
                assertTrue(failed >= 9, wall + " rises " + second + ": " + failed);
            }
        }
    }

    @Test
    void aVanillaJumpDoesNot() {
        for (int floor : new int[] {STONE, SLIME}) {
            for (int wall : new int[] {STONE, SLIME}) {
                assertEquals(0, failures(room(floor, wall), -1.0D), floor + " " + wall);
            }
        }
    }
}
