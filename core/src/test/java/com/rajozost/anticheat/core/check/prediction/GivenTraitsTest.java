package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** The effects and attributes of a modern server, as the engine plays them. */
class GivenTraitsTest {

    private static final int LEVITATION = 25;
    private static final int SLOW_FALLING = 28;

    private final GivenTraits given = new GivenTraits();
    private final ModernSelf self = new ModernSelf();
    private final OwnTraits out = new OwnTraits();

    @Test
    void aPlayerNobodyGaveAnythingMovesPlainly() {
        assertTrue(given.write(self, 1L, out));
        assertEquals(OwnTraits.PLAIN.stepHeight, out.stepHeight);
        assertEquals(OwnTraits.PLAIN.gravity, out.gravity);
        assertEquals(OwnTraits.PLAIN.jumpStrength, out.jumpStrength);
        assertEquals(0, out.levitation);
    }

    @Test
    void anEffectIsPlayedOnceTheClientSurelyHasItAndNotJudgedBefore() {
        given.effect(LEVITATION, 1, 5L, Protocols.V1_21);
        assertFalse(given.write(self, 5L, out));
        assertTrue(given.write(self, 6L, out));
        assertEquals(2, out.levitation);
        given.effect(LEVITATION, -1, 6L, Protocols.V1_21);
        given.effect(SLOW_FALLING, 0, 6L, Protocols.V1_21);
        assertFalse(given.write(self, 6L, out));
        assertTrue(given.write(self, 7L, out));
        assertEquals(0, out.levitation);
        assertTrue(out.slowFalling);
    }

    @Test
    void anEffectOnItsWayIsNotThereYet() {
        given.effect(LEVITATION, 1, 9L, Protocols.V1_21);
        assertTrue(given.write(self, 8L, out));
        assertFalse(out.changing);
        assertEquals(0, out.levitation);
        assertFalse(given.write(self, 9L, out));
        assertTrue(out.changing);
        assertTrue(given.write(self, 10L, out));
        assertFalse(out.changing);
        assertEquals(2, out.levitation);
    }

    @Test
    void whoBeginsToGlideLevitatesNoMore() {
        given.effect(LEVITATION, 1, 1L, Protocols.V1_21);
        given.write(self, 2L, out);
        given.effect(LEVITATION, -1, 5L, Protocols.V1_21);
        self.onGlide(5L);
        assertTrue(given.write(self, 4L, out), "too early: it may not have come");
        assertEquals(2, out.levitation);
        assertTrue(given.write(self, 5L, out));
        assertEquals(0, out.levitation);
        assertFalse(out.changing);
    }

    @Test
    void upTo115AWeakerEffectLeavesTheStronger() {
        for (int protocol : new int[] {Protocols.V1_15, Protocols.V1_16}) {
            given.effect(LEVITATION, -1, 1L, protocol);
            given.effect(LEVITATION, 2, 1L, protocol);
            given.effect(LEVITATION, 0, 1L, protocol);
            assertTrue(given.write(self, 2L, out));
            assertEquals(protocol < Protocols.V1_16 ? 3 : 1, out.levitation);
        }
    }

    @Test
    void aNewPlayerHasNoEffects() {
        given.effect(SLOW_FALLING, 0, 1L, Protocols.V1_21);
        given.newEntity(4L);
        assertFalse(given.write(self, 4L, out));
        assertTrue(given.write(self, 5L, out));
        assertFalse(out.slowFalling);
    }

    @Test
    void anAttributeTheEngineDoesNotPlayIsNotJudged() {
        self.onAttribute(ConnectionEvents.ATTRIBUTE_STEP_HEIGHT, 1.0D, 1L);
        self.onAcked(2L);
        assertTrue(given.write(self, 2L, out));
        assertEquals(1.0F, out.stepHeight);
        self.onAttribute(ConnectionEvents.ATTRIBUTE_BOUNCINESS, 0.5D, 2L);
        self.onAcked(3L);
        assertFalse(given.write(self, 3L, out));
    }
}
