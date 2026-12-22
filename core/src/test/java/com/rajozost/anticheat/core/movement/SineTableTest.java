package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

/** Which sine table the client uses is learned from ticks that land, not from one judged within a slack. */
class SineTableTest {

    private static final BlockStates FLOOR = (x, y, z) -> y < 1 ? 1 << 4 : 0;

    /** Walks off with a motion the predictor does not know: its first ticks are only judged within the slack. */
    private static int tableAfter(long seed, int trig, int ticks) {
        Random random = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.trig = trig;
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.motionX = random.nextDouble() * 0.2D - 0.1D;
        client.motionZ = random.nextDouble() * 0.2D - 0.1D;
        client.onGround = true;
        client.yaw = random.nextFloat() * 360.0F;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.exact = true;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        for (int i = 0; i < ticks; i++) {
            client.yaw += random.nextFloat() * 10.0F - 5.0F;
            client.tick(FLOOR, 1, random.nextInt(3) - 1, false, false);
            t.yaw = client.yaw;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.onGround = client.onGround;
            predictor.tick(FLOOR, t);
        }
        assertTrue(ticks < 10 || predictor.strict());
        return predictor.trig();
    }

    @Test
    void aTickJudgedWithinASlackDoesNotDecideTheTable() {
        for (long seed = 0; seed < 200; seed++) {
            assertEquals(PlayerPhysics.TRIG_VANILLA, tableAfter(seed, PlayerPhysics.TRIG_VANILLA, 3), "seed " + seed);
        }
    }

    @Test
    void ticksThatLandDecideIt() {
        for (long seed = 0; seed < 50; seed++) {
            assertEquals(PlayerPhysics.TRIG_FAST, tableAfter(seed, PlayerPhysics.TRIG_FAST, 20), "seed " + seed);
            assertEquals(PlayerPhysics.TRIG_MODERN, tableAfter(seed, PlayerPhysics.TRIG_MODERN, 60), "seed " + seed);
        }
    }
}
