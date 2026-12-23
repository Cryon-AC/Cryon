package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    /**
     * Found by the physics oracle (vanilla 1.8.8 against this model): {@code Entity.moveEntity} calls the walking
     * {@code onEntityCollidedWithBlock} only when {@code canTriggerWalking}, which {@code EntityPlayer} answers with
     * {@code !capabilities.isFlying}; so a flying player that lands on slime keeps its motion (the model slowed it to
     * 0.4x). Numbers from the oracle's run (flying, sprinting, forward and strafe, on slime over stone).
     */
    @Test
    void flyingOverSlimeIsNotSlowedByIt() {
        BlockStates w = (x, y, z) -> y <= 63 ? 1 << 4 : x == 5 && y == 64 && (z == -1 || z == 0) ? 165 << 4 : 0;
        PlayerPhysics p = flyer(65.0);
        p.x = 6.040004870536778;
        p.z = 0.18990544513353907;
        p.motionX = -0.06906430174789178;
        p.motionY = -0.00924282012608636;
        p.motionZ = 0.11811858739123544;
        p.onGround = true;
        p.yaw = 77.154816F;
        p.sprinting = true;
        p.airSprinting = true;
        p.moveSpeed = (float) (0.10000000149011612D * (1.0D + 0.30000001192092896D));
        p.tick(w, 1, 1, false, false);
        assertEquals(5.901759834333301, p.x, 1.0E-12);
        assertEquals(0.41808772694225116, p.z, 1.0E-12);
        assertEquals(-0.07548179853450783, p.motionX, 1.0E-12);
        assertEquals(-0.005545692075651816, p.motionY, 1.0E-12);
        assertEquals(0.12458754033872697, p.motionZ, 1.0E-12);
    }

    /**
     * A still stone floor at y 4 with flowing water (level 1) at (0, 5, 0) and a lower level (2) east of it: the flow
     * pushes east, 0.014 a tick ({@code World.handleMaterialAcceleration}).
     */
    private static final BlockStates FLOW = (x, y, z) -> y <= 4 ? 1 << 4
            : y == 5 && z == 0 && x == 0 ? 8 << 4 | 1 : y == 5 && z == 0 && x == 1 ? 8 << 4 | 2 : 0;

    /**
     * {@code handleMaterialAcceleration} pushes only an entity that {@code isPushedByWater}, which {@code EntityPlayer}
     * answers with {@code !capabilities.isFlying}: a flying player in flowing water is in the water but not pushed.
     * (Found by the oracle's flying-fluids scenario: 1,421 of 7,200 ticks differed.)
     */
    @Test
    void flyingInFlowingWaterIsNotPushed() {
        PlayerPhysics p = flyer(5.0);
        p.tick(FLOW, 0, 0, false, false);
        assertTrue(p.inWater);
        assertEquals(0.5, p.x, 0.0);
        assertEquals(0.0, p.motionX, 0.0);
        assertEquals(5.0, p.y, 0.0);
    }

    /**
     * A double tap starts the flight in {@code onLivingUpdate}, after the water test of {@code onEntityUpdate}: that
     * tick's push is the walking player's, and the move then flies with it.
     */
    @Test
    void flightStartedInFlowingWaterIsPushedThatTick() {
        PlayerPhysics p = flyer(5.0);
        p.flyToggle = PlayerPhysics.TOGGLE_START;
        p.tick(FLOW, 0, 0, false, false);
        assertTrue(p.inWater);
        assertEquals(0.5 + 0.014, p.x, 1.0E-15);
        assertEquals((0.0 + 0.014) * 0.91F, p.motionX, 1.0E-15);
        // The next tick starts flying: no push.
        p.flyToggle = 0;
        double x = p.x;
        double m = p.motionX;
        p.tick(FLOW, 0, 0, false, false);
        assertEquals(x + m, p.x, 1.0E-15);
    }

    /** {@code EntityPlayer.setInWeb} does nothing while flying: a flying player is never caught by a cobweb. */
    @Test
    void flyingThroughACobwebIsNotCaught() {
        BlockStates w = (x, y, z) -> y <= 4 ? 1 << 4 : x == 0 && y == 5 && z == 0 ? 30 << 4 : 0;
        PlayerPhysics p = flyer(5.0);
        p.motionX = 0.1;
        p.tick(w, 0, 0, false, false);
        assertFalse(p.inWeb);
        assertEquals(0.6, p.x, 1.0E-15);
        assertEquals(0, p.inside.webAt(w));
        p.tick(w, 0, 0, false, false);
        assertEquals(0.6 + 0.1 * 0.91F, p.x, 1.0E-15);
        // Walking, the same move is caught: the next one is a quarter.
        PlayerPhysics q = flyer(5.0);
        q.flying = false;
        q.motionX = 0.1;
        q.tick(w, 0, 0, false, false);
        assertTrue(q.inWeb);
        assertEquals(1, q.inside.webAt(w));
    }
}
