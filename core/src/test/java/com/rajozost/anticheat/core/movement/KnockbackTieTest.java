package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A knockback the client may already have (its transaction is not answered yet) that ends where the tick without it
 * does: both are possible, so the next ticks do not owe it.
 */
class KnockbackTieTest {

    /** A stone floor at y 0 with walls at x 8 and z 12: a corner at 8, 12. */
    private static final BlockStates CORNER = (x, y, z) -> y == 0 || y > 0 && y < 5 && (x == 8 || z == 12) ? 1 << 4 : 0;

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();

    private void tick(boolean jump) {
        client.moveSpeed = 0.1F;
        client.jumpTicks = 0;
        client.tick(CORNER, 0, 0, jump, false);
        t.exact = true;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(CORNER, t);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    private void standInCorner() {
        client.x = 8.0D - PlayerPhysics.HALF_WIDTH;
        client.y = 1.0D;
        client.z = 12.0D - PlayerPhysics.HALF_WIDTH;
        client.onGround = true;
        for (int i = 0; i < 8; i++) {
            tick(false);
        }
        assertTrue(predictor.strict());
    }

    /** A knockback the client may have before the next tick. */
    private void pending(double x, double y, double z) {
        t.velocity = 1;
        t.velX = x;
        t.velY = y;
        t.velZ = z;
    }

    @Test
    void aKnockbackIntoACornerDuringAJumpMayHaveCome() {
        standInCorner();
        // The jump sets the vertical motion, the walls take the rest: with and without it, the client ends here.
        pending(0.4D, 0.36D, 0.3D);
        tick(true);
        assertEquals(0b11, predictor.velocityTies());
    }

    @Test
    void aKnockbackOutOfTheCornerDidNotCome() {
        standInCorner();
        pending(-0.4D, 0.36D, -0.3D);
        tick(true);
        assertEquals(0b1, predictor.velocityTies());
    }
}
