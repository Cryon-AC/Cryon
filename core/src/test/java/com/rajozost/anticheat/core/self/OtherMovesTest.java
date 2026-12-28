package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

/** When a client may glide or spin. */
class OtherMovesTest {

    private static final int GLIDES = 0x80;

    private final OtherMoves moves = new OtherMoves();

    @Test
    void aFlagIsPossibleFromWhenItIsWrittenUntilTheClientSurelyLostIt() {
        moves.onFlags(GLIDES, 1L);
        assertTrue(moves.possible());
        moves.onAcked(2L, 2L);
        moves.onFlags(0, 3L);
        assertTrue(moves.possible());
        moves.onAcked(4L, 4L);
        assertFalse(moves.possible());
    }

    @Test
    void aTridentSpins() {
        moves.onUse(ConnectionEvents.USE_FLAG_SPIN, 1L);
        assertTrue(moves.possible());
        moves.onUse(0, 1L);
        moves.onAcked(2L, 2L);
        assertFalse(moves.possible());
    }

    @Test
    void itsOwnStartHoldsUntilTheServerAnswersOrDoesNotForLong() {
        moves.onGlide(10L);
        moves.onAcked(10L, 10L);
        assertTrue(moves.glideStarted());
        moves.onFlags(0, 12L);
        moves.onAcked(12L, 12L);
        assertTrue(moves.glideStarted(), "the answer is still on its way");
        moves.onAcked(13L, 13L);
        assertFalse(moves.glideStarted());

        moves.onGlide(20L);
        moves.onAcked(119L, 120L);
        assertTrue(moves.glideStarted());
        moves.onAcked(120L, 121L);
        assertFalse(moves.glideStarted(), "never answered");
    }
}
