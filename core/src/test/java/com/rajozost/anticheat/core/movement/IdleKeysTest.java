package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A 1.9-1.21.1 client sends nothing for a tick that moves less than 0.03 from the last sent position. Its keys may
 * change between two such ticks.
 */
class IdleKeysTest {

    private static final int PROTOCOL = 498;
    private static final BlockStates FLOOR = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return PROTOCOL;
        }
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private double sentX;
    private double sentZ;
    private int hidden;

    /** One tick sneaking with these keys, sent if it moved far enough. */
    private void tick(int forward, int strafe) {
        tick(forward, strafe, true, false);
    }

    /** {@code reminder}: sent wherever it ended, as every 20th tick is. */
    private void tick(int forward, int strafe, boolean sneak, boolean reminder) {
        client.moveSpeed = 0.1F;
        client.crouched = client.sneaking;
        client.sneaking = sneak;
        client.tick(FLOOR, forward, strafe, false, false);
        double dx = client.x - sentX;
        double dy = client.y - t.y;
        double dz = client.z - sentZ;
        if (!reminder && dx * dx + dy * dy + dz * dz <= 9.0E-4D) {
            hidden++;
            return;
        }
        t.protocol = PROTOCOL;
        t.ghosts = hidden;
        hidden = 0;
        t.exact = true;
        t.sneaking = sneak;
        t.x = sentX = client.x;
        t.y = client.y;
        t.z = sentZ = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(FLOOR, t);
        t.reset = false;
    }

    @Test
    void keysPressedBetweenTwoIdleTicksAreFollowed() {
        assertTrue(Protocols.newerThan18(PROTOCOL));
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 10; i++) {
            tick(1, 0);
        }
        assertTrue(predictor.strict());
        // Slides on without keys, then walks back: the second of these ends near where the last packet was sent.
        tick(0, 0);
        tick(0, 0);
        tick(-1, 1);
        assertEquals(2, hidden);
        tick(-1, 1);
        assertEquals(0, hidden);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
        tick(-1, 1);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    /** Walks back, taps forward for one tick and lets go: two idle ticks with keys of their own, then a sent one. */
    @Test
    void aTapInTheFirstIdleTickIsFollowed() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 27; i++) {
            tick(i < 20 ? 0 : -1, 0, false, i < 20);
        }
        assertTrue(predictor.strict());
        tick(1, 0, false, false);
        tick(0, 0, false, false);
        assertEquals(2, hidden);
        tick(0, 0, false, false);
        assertEquals(0, hidden);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    @Test
    void theIdleTickThatReleasesSneakStillCrouches() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0, 0, true, true);
        }
        assertTrue(predictor.strict());
        // The pose comes from the tick before: 0.3 of the speed once more, within the 0.03.
        tick(1, 0, false, false);
        assertEquals(1, hidden);
        tick(1, 0, false, false);
        assertEquals(0, hidden);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    /** It crouches where it stands and then sets off: the first step is slowed already and stays within the 0.03. */
    @Test
    void sneakingBeforeTheFirstStepIsFollowed() {
        for (int still = 1; still <= 4; still++) {
            client.x = 0.5D;
            client.y = 1.0D;
            client.z = 0.5D;
            client.onGround = true;
            for (int i = 0; i < 20; i++) {
                tick(0, 0, false, true);
            }
            assertTrue(predictor.strict());
            for (int i = 0; i < still; i++) {
                tick(0, 0, true, false);
            }
            tick(1, 0, true, false);
            assertEquals(still + 1, hidden);
            tick(1, 0, true, false);
            assertEquals(0, hidden);
            assertTrue(predictor.judged());
            assertEquals(0.0D, predictor.offset(), 1.0E-9D, still + " ticks crouched");
            t.reset = true;
        }
    }

    /** A hit that lifts a falling player by less than the threshold: the tick that takes it is not sent. */
    @Test
    void anIdleTickMayTakeTheKnockback() {
        client.x = 0.5D;
        client.y = 8.0D;
        client.z = 0.5D;
        for (int i = 0; i < 12; i++) {
            tick(0, 0, false, false);
        }
        assertTrue(predictor.strict());
        assertEquals(0, hidden);
        client.motionY = 0.0141D;
        tick(0, 0, false, false);
        assertEquals(1, hidden);
        t.velocity = 2;
        t.velX = 0.0D;
        t.velY = 0.0141D;
        t.velZ = 0.0D;
        tick(0, 0, false, false);
        assertEquals(0, hidden);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
        assertTrue(predictor.usedVelocity());
        assertEquals(1 << 1, predictor.velocityTies());
        t.velocity = 0;
        tick(0, 0, false, false);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    /** The same knockback, and a client that falls on as if there were none. */
    @Test
    void theKnockbackOfAnIdleTickIsStillOwed() {
        client.x = 0.5D;
        client.y = 8.0D;
        client.z = 0.5D;
        for (int i = 0; i < 12; i++) {
            tick(0, 0, false, false);
        }
        t.velocity = 2;
        t.velX = 0.0D;
        t.velY = 0.0141D;
        t.velZ = 0.0D;
        hidden = 1;
        tick(0, 0, false, false);
        assertTrue(predictor.judged());
        assertTrue(predictor.offset() > 0.3D);
    }

    /**
     * Two teleports a tick apart, and between their answers an idle tick that began to sprint: the second answer clears
     * its move, not the sprint the next tick's air speed comes from.
     */
    @Test
    void anIdleTickBetweenTwoAnswersKeepsItsSprint() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0, 0, false, true);
        }
        assertTrue(predictor.strict());
        for (int i = 0; i < 2; i++) {
            answer(4.0D, i * 0.02D);
            if (i == 0) {
                // There without motion, sent: the last position was elsewhere.
                teleported();
                tick(0, 0, false, false);
                assertEquals(0, hidden);
                assertEquals(0.0D, predictor.offset(), 1.0E-9D);
                answer(4.0D, 0.0D);
            }
            client.airSprinting = client.sprinting;
            client.sprinting = true;
            t.sprinting = true;
            if (i == 1) {
                teleported();
            }
            tick(1, 0, false, false);
            assertEquals(1 - i, hidden, "0.0255 from a standing start in the air");
        }
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    /** The same with the shift key: 1.14+ takes the pose from the tick before, so the next tick is slowed already. */
    @Test
    void anIdleTickBetweenTwoAnswersKeepsItsCrouch() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0, 0, false, true);
        }
        answer(4.0D, 0.0D);
        teleported();
        tick(0, 0, false, false);
        assertEquals(0, hidden);
        answer(4.0D, 0.0D);
        tick(0, 0, true, false);
        assertEquals(1, hidden);
        answer(4.0D, 0.02D);
        teleported();
        tick(1, 0, true, true);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    private void answer(double y, double z) {
        client.x = 0.5D;
        client.y = y;
        client.z = 0.5D + z;
        client.motionX = 0.0D;
        client.motionY = 0.0D;
        client.motionZ = 0.0D;
        client.placed();
    }

    private void teleported() {
        t.reset = true;
        t.resetKeeps = 0;
        t.resetDoubt = ClientTick.ANSWER_OR_TICK;
        t.resetX = client.x;
        t.resetY = client.y;
        t.resetZ = client.z;
        t.resetSentX = sentX;
        t.resetSentY = t.y;
        t.resetSentZ = sentZ;
    }
}
