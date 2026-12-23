package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** After a stop the first position hides up to 0.03 of the move, and the move of the second one shows all of the motion. */
class ShownMotionTest {

    private static final int STONE = 1 << 4;
    private static final int ICE = 79 << 4;

    private int floor = STONE;
    private final BlockStates world = (x, y, z) -> y == 0 ? floor : 0;
    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();

    @Test
    void theThirdPositionAfterAStopIsJudgedStrictly() {
        stop();
        tick(1, false);
        assertFalse(predictor.strict());
        tick(1, false);
        assertFalse(predictor.strict());
        assertTrue(predictor.judged());
        assertTrue(predictor.tolerance() < 0.041D, "0.03 and the loose margin, was 0.18: " + predictor.tolerance());
        tick(1, false);
        assertTrue(predictor.strict());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    @Test
    void aStepAddedToTheSecondPositionFails() {
        stop();
        tick(1, false);
        client.z += 0.06D;
        tick(1, false);
        assertTrue(predictor.judged());
        assertTrue(predictor.offset() > predictor.tolerance(), "off " + predictor.offset());
    }

    @Test
    void aJumpFromAStopIsFollowed() {
        stop();
        for (int i = 0; i < 14; i++) {
            tick(1, i == 0);
            assertTrue(predictor.offset() <= Math.max(1.0E-9D, predictor.tolerance() - 1.0E-5D), "tick " + i);
        }
        assertTrue(predictor.strict());
    }

    @Test
    void onIceToo() {
        floor = ICE;
        stop();
        int sent = 0;
        for (int i = 0; i < 8; i++) {
            // On ice the first steps are too short to be sent.
            tick(i % 4 == 3 ? 0 : 1, false);
            sent += t.exact ? 1 : 0;
            assertTrue(predictor.offset() <= predictor.tolerance(), "tick " + i);
            assertEquals(sent > 2, predictor.strict(), "tick " + i);
        }
        assertTrue(sent > 3);
    }

    /** Stands until a client that has slid on for a while sends no position any more. */
    private void stop() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 8; i++) {
            tick(1, false);
        }
        assertTrue(predictor.strict());
        int left = 0;
        for (int i = 0; i < 400 && left < 10; i++) {
            tick(0, false);
            left = t.exact ? 0 : left + 1;
        }
        assertEquals(10, left);
    }

    private void tick(int forward, boolean jump) {
        client.moveSpeed = 0.1F;
        client.tick(world, forward, 0, jump, false);
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = dx * dx + dy * dy + dz * dz > 9.0E-4D;
        if (t.exact) {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        }
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(world, t);
    }
}
