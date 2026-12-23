package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The floor goes in the tick the player jumps off it: the jump asks only where the last move ended. */
class DugWhileJumpingTest {

    private static final int STONE = 1 << 4;

    private boolean floor = true;
    private final BlockStates world = (x, y, z) -> y == 0 && floor ? STONE : 0;

    @Test
    void aJumpOffAFloorThatIsGoneIsExplained() {
        for (int gone = 1; gone < 24; gone++) {
            for (int jump = Math.max(0, gone - 14); jump <= gone; jump++) {
                String what = "gone " + gone + " jump " + jump;
                assertEquals(0, run(gone, jump, 0.0D), what);
            }
        }
    }

    @Test
    void aJumpWithoutAFloorIsNot() {
        assertTrue(run(12, 14, 0.42D) > 0);
    }

    /** Failures of a client that walks, jumps in tick {@code jump} and loses its floor in tick {@code gone}. */
    private int run(int gone, int jump, double push) {
        floor = true;
        PlayerPhysics client = new PlayerPhysics();
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        int failed = 0;
        for (int i = 0; i < 30; i++) {
            floor = i < gone;
            client.moveSpeed = 0.1F;
            client.onGround |= push > 0.0D && i == jump;
            client.tick(world, 1, 0, i == jump, false);
            t.exact = true;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.onGround = client.onGround || push > 0.0D;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(world, t);
            failed += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
        assertTrue(predictor.judgedTicks() > 10);
        return failed;
    }
}
