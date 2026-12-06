package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Flight in {@link PlayerPhysics} against values worked out by hand from the 1.8.9 client
 * ({@code EntityPlayerSP.onLivingUpdate} adds {@code flySpeed * 3} up or down before the move,
 * {@code EntityPlayer.moveEntityWithHeading} sets {@code jumpMovementFactor} to {@code flySpeed} (x2 sprinting) and the
 * vertical motion after the move to the one before it x 0.6).
 */
class FlightPhysicsTest {

    /** Open air from y 1 up, stone below, and a stone ceiling at y 10 (the cells 10.0-11.0). */
    private static final BlockStates SKY = (x, y, z) -> y <= 0 || y == 10 ? 1 << 4 : 0;

    private static PlayerPhysics flyer(double y) {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5;
        p.y = y;
        p.z = 0.5;
        p.flying = true;
        p.flySpeed = 0.05F;
        return p;
    }

    @Test
    void hoveringStaysPut() {
        PlayerPhysics p = flyer(5.0);
        for (int i = 0; i < 40; i++) {
            p.tick(SKY, 0, 0, false, false);
        }
        assertEquals(5.0, p.y, 0.0);
        assertEquals(0.0, p.motionY, 0.0);
    }

    @Test
    void holdingJumpClimbsToSevenAndAHalfBlocksPerSecond() {
        PlayerPhysics p = flyer(1.0);
        double up = (double) (0.05F * 3.0F);
        double motion = 0.0;
        double y = 1.0;
        for (int i = 0; i < 12; i++) {
            // Below 0.005 is cut before the move; never here.
            motion += up;
            y += motion;
            motion *= 0.6;
            p.tick(SKY, 0, 0, true, false);
            assertEquals(y, p.y, 1.0E-12, "tick " + i);
            assertEquals(motion, p.motionY, 1.0E-12, "tick " + i);
        }
        // Terminal: up / (1 - 0.6) = 0.375 blocks per tick.
        assertTrue(Math.abs(p.motionY / 0.6 - 0.375) < 0.01);
    }

    @Test
    void sneakingDescendsAndCancelsJump() {
        PlayerPhysics p = flyer(5.0);
        p.sneaking = true;
        p.tick(SKY, 0, 0, false, false);
        assertEquals(5.0 - (double) (0.05F * 3.0F), p.y, 1.0E-12);
        PlayerPhysics q = flyer(5.0);
        q.sneaking = true;
        q.tick(SKY, 0, 0, true, false);
        assertEquals(5.0, q.y, 1.0E-12);
    }

    @Test
    void horizontalSpeedReachesTheKnownCreativeFlySpeeds() {
        for (boolean sprint : new boolean[]{false, true}) {
            PlayerPhysics p = flyer(5.0);
            p.sprinting = sprint;
            double last = 0.0;
            for (int i = 0; i < 200; i++) {
                double z0 = p.z;
                p.tick(SKY, 1, 0, false, false);
                last = p.z - z0;
            }
            // moveFlying: 0.98 x flySpeed (x2 sprinting) per tick, air friction 0.91.
            double accel = (double) (0.98F * (sprint ? 0.1F : 0.05F));
            assertEquals(accel / (1.0 - 0.91), last, 1.0E-3, "sprint " + sprint);
            // 10.9 and 21.8 blocks per second.
            assertEquals(sprint ? 21.8 : 10.9, last * 20.0, 0.05);
        }
    }

    @Test
    void ceilingDoesNotStopTheVerticalMotion() {
        // Head at 9.95 + 1.8 = 11.75 would be inside the ceiling: the move is clipped to touch it at 10.0 - 1.8.
        PlayerPhysics p = flyer(8.0);
        p.motionY = 0.3;
        p.tick(SKY, 0, 0, false, false);
        assertEquals(10.0 - PlayerPhysics.HEIGHT, p.y, 1.0E-9);
        // Vanilla walking would zero it; flying keeps 0.3 x 0.6.
        assertEquals(0.3 * 0.6, p.motionY, 1.0E-12);
    }

    @Test
    void doubleJumpFromTheGroundKeepsTheJump() {
        // The toggle tick: the fly lift comes first, then the jump sets 0.42, the move uses it and 0.6 of it stays.
        PlayerPhysics p = flyer(1.0);
        p.onGround = true;
        p.tick(SKY, 0, 0, true, false);
        assertEquals(1.0 + (double) 0.42F, p.y, 1.0E-12);
        assertEquals((double) 0.42F * 0.6, p.motionY, 1.0E-12);
    }

    @Test
    void walkingIsUnchanged() {
        PlayerPhysics a = flyer(1.0);
        a.flying = false;
        a.onGround = true;
        PlayerPhysics b = new PlayerPhysics();
        b.x = 0.5;
        b.y = 1.0;
        b.z = 0.5;
        b.onGround = true;
        for (int i = 0; i < 30; i++) {
            a.tick(SKY, 1, 1, i % 7 == 0, false);
            b.tick(SKY, 1, 1, i % 7 == 0, false);
        }
        assertEquals(b.x, a.x, 0.0);
        assertEquals(b.y, a.y, 0.0);
        assertEquals(b.z, a.z, 0.0);
    }

    /** A pool of {@code liquid} (state) at y 1-2 over stone, open air above. */
    private static BlockStates pool(int liquid) {
        return (x, y, z) -> y <= 0 ? 1 << 4 : y <= 2 ? liquid : 0;
    }

    @Test
    void flyingInWaterOrLavaTakesTheAirBranch() {
        // EntityLivingBase.moveEntityWithHeading: !isInWater() || isFlying, then !isInLava() || isFlying.
        for (int liquid : new int[]{9 << 4, 11 << 4}) {
            PlayerPhysics p = flyer(1.5);
            p.tick(pool(liquid), 1, 0, false, false);
            PlayerPhysics q = flyer(1.5);
            q.tick(SKY, 1, 0, false, false);
            assertTrue(liquid == 9 << 4 ? p.inWater : p.inLava, "liquid " + liquid);
            // Still water pushes nothing: the same move as in the air (flySpeed 0.05 forward, friction 0.91).
            assertEquals(q.z, p.z, 1.0E-12, "liquid " + liquid);
            assertEquals(q.motionZ, p.motionZ, 1.0E-12, "liquid " + liquid);
            assertEquals(0.0, p.motionY, 0.0, "liquid " + liquid);
        }
    }
}
