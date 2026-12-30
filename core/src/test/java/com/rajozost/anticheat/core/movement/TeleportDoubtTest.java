package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Two teleports to one place: the tick after the first answer ends there as well, in a packet the second answer would
 * be too. Which of the two it was shows only in the ticks after it, so both are followed.
 */
class TeleportDoubtTest {

    private static final double GRAVITY = 0.0784000015258789D;

    private final PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();
    private final PlayerPhysics client = PlayerPhysicsTest.standing(0.5D, 64.0D, 0.5D);
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();

    TeleportDoubtTest() {
        for (int i = 0; i < 24; i++) {
            move(i % 12 == 0);
            send();
        }
        assertTrue(predictor.strict());
    }

    private void move(boolean jump) {
        client.moveSpeed = 0.1F;
        client.tick(w, 0, 0, jump, false);
    }

    /** {@code handlePlayerPosLook}: there, without motion. */
    private void answer(double y) {
        client.y = y;
        client.motionX = 0.0D;
        client.motionY = 0.0D;
        client.motionZ = 0.0D;
        client.placed();
    }

    private void send() {
        t.exact = true;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(w, t);
        t.reset = false;
        t.maybeAnswer = false;
    }

    private void answered(double y, int doubt) {
        t.reset = true;
        t.resetKeeps = 0;
        t.resetX = client.x;
        t.resetY = y;
        t.resetZ = client.z;
        t.resetSentX = client.x;
        t.resetSentY = 64.0D;
        t.resetSentZ = client.z;
        t.resetDoubt = doubt;
    }

    private void assertExplained() {
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    @Test
    void theSecondAnswerWasTheTickAfterTheFirst() {
        answer(66.0D);
        move(false);
        assertEquals(66.0D, client.y);
        answered(66.0D, ClientTick.ANSWER_OR_NEXT_TICK);
        move(false);
        assertEquals(66.0D - GRAVITY, client.y, 1.0E-9D);
        send();
        assertExplained();
        move(false);
        send();
        assertExplained();
    }

    @Test
    void theSecondAnswerWasOne() {
        answer(66.0D);
        answered(66.0D, ClientTick.ANSWER_OR_NEXT_TICK);
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertExplained();
        }
    }

    @Test
    void aConfirmedAnswerIsNoTick() {
        answer(66.0D);
        move(false);
        answered(66.0D, ClientTick.ANSWER_SURE);
        move(false);
        send();
        assertEquals(GRAVITY, predictor.offset(), 1.0E-9D);
    }

    @Test
    void theAnswerWasAJumpOnTheSpotThroughThePlace() {
        // Set back to a height the client passes in every jump: this jump's tick there came before the answer.
        move(true);
        send();
        move(false);
        answered(client.y, ClientTick.ANSWER_OR_TICK);
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertExplained();
        }
    }

    /** A tick at the top of its jump went unseen, and a teleport a block up from there kept the motion after it. */
    @Test
    void theMotionKeptOverATickUnseenIsLearned() {
        for (boolean told : new boolean[] {false, true}) {
            move(true);
            send();
            while (client.motionY > 0.01D) {
                move(false);
                send();
            }
            double sent = client.y;
            move(false);
            assertEquals(0.0D, client.y - sent, 0.03D);
            client.y += 1.0D;
            client.placed();
            answered(client.y, ClientTick.ANSWER_SURE);
            t.resetKeeps = 7;
            t.resetUnseen = told;
            t.resetSentY = sent;
            move(false);
            send();
            assertEquals(told, !predictor.judged());
            assertEquals(GRAVITY, predictor.offset(), 1.0E-3D);
            for (int i = 0; i < 30; i++) {
                move(false);
                send();
                assertTrue(predictor.offset() <= predictor.tolerance(), told + ", off " + predictor.offset());
            }
            assertTrue(predictor.strict());
        }
    }

    @Test
    void theAnswerCameInTheTicksPlace() {
        // The first answer's tick was taken for the second answer, and the second answer for a tick.
        answer(66.0D);
        answered(66.0D, ClientTick.ANSWER_OR_NEXT_TICK);
        move(false);
        answer(66.0D);
        t.maybeAnswer = true;
        send();
        assertExplained();
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertExplained();
        }
    }

    @Test
    void anAnswerWhereNoTickEndsIsNotJudged() {
        answer(66.0D);
        answered(66.0D, ClientTick.ANSWER_SURE);
        move(false);
        send();
        move(false);
        send();
        assertExplained();
        answer(66.0D);
        client.onGround = false;
        t.maybeAnswer = true;
        send();
        assertFalse(predictor.judged());
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertExplained();
        }
    }

    @Test
    void aClientThatStaysThereIsSeen() {
        answer(66.0D);
        answered(66.0D, ClientTick.ANSWER_OR_NEXT_TICK);
        send();
        assertExplained();
        send();
        assertTrue(predictor.judged());
        assertEquals(GRAVITY, predictor.offset(), 1.0E-9D);
    }

    /** The packet taken for the second answer was the first one's tick: the client reported the place in it. */
    @Test
    void aPositionLeftOutAfterThatTickIsNearTheTeleportsPlace() {
        double sent = client.x;
        client.x += 3.0D;
        answer(64.028D);
        move(false);
        answered(64.028D, ClientTick.ANSWER_OR_NEXT_TICK);
        t.resetSentX = sent;
        move(false);
        assertEquals(64.0D, client.y, "lands, 0.028 lower: not sent");
        leaveOut();
        assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        for (int i = 0; i < 4; i++) {
            move(i == 0);
            send();
            assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        }
    }

    /** The same after standing still, with a teleport that leaves one axis alone (oracle, terrain-sneak, seed 23114). */
    @Test
    void aPositionLeftOutAfterThatTickOfARelativeAnswerToo() {
        for (int i = 0; i < 3; i++) {
            move(false);
            leaveOut();
        }
        answer(65.0D);
        answered(65.0D, ClientTick.ANSWER_OR_NEXT_TICK);
        t.resetKeeps = 4; // z
        move(false);
        assertEquals(65.0D, client.y, "hangs there: not sent");
        leaveOut();
        assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        }
    }

    /** A real answer, and a tick that ends near the last sent position from there: that one was left out after it. */
    @Test
    void aPositionLeftOutNearTheLastSentOneIsNearThatOne() {
        answer(66.0D);
        answered(66.0D, ClientTick.ANSWER_OR_TICK);
        t.resetSentY = 66.0D - 0.01D;
        move(false);
        leaveOut();
        assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        for (int i = 0; i < 4; i++) {
            move(false);
            send();
            assertTrue(predictor.offset() <= predictor.tolerance(), "off " + predictor.offset());
        }
    }

    private void leaveOut() {
        t.exact = false;
        t.onGround = client.onGround;
        predictor.tick(w, t);
        t.reset = false;
    }
}
