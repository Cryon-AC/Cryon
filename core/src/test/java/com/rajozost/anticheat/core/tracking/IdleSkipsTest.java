package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which ticks may have been a sprint jump, whose push a proof of no skipped tick must leave room for. */
class IdleSkipsTest {

    private static final double[] STANDING = {(double) 1.8F};

    private static boolean jumped(double y, double dy, boolean onGround) {
        return IdleSkips.mayHaveJumped(y, dy, onGround, STANDING, 1);
    }

    @Test
    void aJumpRisesOrIsHeldByABlockAtTheHead() {
        assertTrue(jumped(64.0D, 0.42D, false));
        assertTrue(jumped(63.2D, 0.0D, true));
        assertFalse(jumped(64.0D, 0.0D, true));
    }

    /** {@code Entity.move} steps up beside the jump and goes all the way down again. */
    @Test
    void aStepTakesTheRiseOfAJumpBack() {
        assertTrue(jumped(64.0D, 0.0D, false));
        assertTrue(jumped(64.5D, -0.5D, false));
        assertTrue(jumped(64.0625D, -0.0625D, false));
    }

    @Test
    void aFallIsNoJump() {
        assertFalse(jumped(64.0D, -0.0784000015258789D, false));
        assertFalse(jumped(64.5D, -0.5D, true));
        assertFalse(jumped(65.0D, -1.0D, false));
    }
}
