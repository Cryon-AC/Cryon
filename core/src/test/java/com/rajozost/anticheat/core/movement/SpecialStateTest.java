package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

class SpecialStateTest {

    private final SpecialState s = new SpecialState();

    @Test
    void effectIsUncertainUntilAnswered() {
        s.effect(SpecialState.LEVITATION, 1, 10L, 9L);
        assertTrue(s.certain(SpecialState.LEVITATION_LEVEL, 9L), "not processed before its transaction is answered");
        assertEquals(0, s.high(SpecialState.LEVITATION_LEVEL, 9L));
        assertEquals(0, s.low(SpecialState.LEVITATION_LEVEL, 10L));
        assertEquals(2, s.high(SpecialState.LEVITATION_LEVEL, 10L));
        assertFalse(s.certain(SpecialState.LEVITATION_LEVEL, 10L));
        assertEquals(2, s.low(SpecialState.LEVITATION_LEVEL, 11L));
        assertTrue(s.certain(SpecialState.LEVITATION_LEVEL, 11L));
        s.effect(SpecialState.LEVITATION, -1, 20L, 11L);
        assertEquals(2, s.low(SpecialState.LEVITATION_LEVEL, 12L));
        assertEquals(0, s.low(SpecialState.LEVITATION_LEVEL, 20L));
        assertEquals(2, s.high(SpecialState.LEVITATION_LEVEL, 20L));
        assertEquals(0, s.high(SpecialState.LEVITATION_LEVEL, 21L));
        s.effect(7, 3, 30L, 21L);
        assertTrue(s.certain(SpecialState.SLOW_FALLING_LEVEL, 21L), "other effects are not tracked here");
    }

    /** The effects the movement code has no rule for, and what a new player entity has of them. */
    @Test
    void anUnknownEffectIsPossibleUntilTheClientSurelyLostIt() {
        long seq = 10L;
        for (int effect : new int[] {SpecialState.LEVITATION, SpecialState.SLOW_FALLING, SpecialState.DOLPHINS_GRACE,
            SpecialState.WEAVING}) {
            assertFalse(s.effectPossible(seq - 1));
            s.effect(effect, 0, seq, seq - 1);
            assertFalse(s.effectPossible(seq - 1));
            assertTrue(s.effectPossible(seq));
            assertTrue(s.effectPossible(seq + 1));
            s.newEntity(seq + 2, seq + 1);
            assertTrue(s.effectPossible(seq + 2));
            assertFalse(s.effectPossible(seq + 3));
            seq += 10L;
        }
        s.effect(7, 3, seq, seq - 1);
        assertFalse(s.effectPossible(seq + 1));
    }

    @Test
    void severalInFlightWidenTheRange() {
        s.effect(SpecialState.SLOW_FALLING, 0, 10L, 9L);
        s.effect(SpecialState.SLOW_FALLING, 4, 12L, 9L);
        assertEquals(0, s.low(SpecialState.SLOW_FALLING_LEVEL, 11L));
        assertEquals(5, s.high(SpecialState.SLOW_FALLING_LEVEL, 11L));
        assertEquals(5, s.low(SpecialState.SLOW_FALLING_LEVEL, 13L));
    }

    @Test
    void glidingStartsOnTheClientFrom115() {
        s.clientStartGliding(Protocols.V1_14, 5L);
        assertEquals(0, s.high(SpecialState.GLIDING, 5L), "1.14 waits for the server");
        s.serverFlags(SpecialState.FLAG_FALL_FLYING, 6L, 5L);
        assertEquals(1, s.high(SpecialState.GLIDING, 6L));
        assertEquals(0, s.low(SpecialState.GLIDING, 6L));
        assertEquals(1, s.low(SpecialState.GLIDING, 7L));

        s.reset();
        s.clientStartGliding(Protocols.V1_15, 5L);
        assertTrue(s.certain(SpecialState.GLIDING, 5L));
        assertEquals(1, s.low(SpecialState.GLIDING, 5L));
        // Landing: only the server clears it, once its flag is answered.
        s.serverFlags(0, 8L, 5L);
        assertEquals(0, s.low(SpecialState.GLIDING, 8L));
        assertEquals(1, s.high(SpecialState.GLIDING, 8L));
        assertEquals(0, s.high(SpecialState.GLIDING, 9L));
    }
}
