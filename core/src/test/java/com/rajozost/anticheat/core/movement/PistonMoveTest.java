package com.rajozost.anticheat.core.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PistonMoveTest {

    private static final int STONE = 1 << 4;

    @Test
    void aStraightRowIsPlayedAlikeByA17Client() {
        // East from 0,64,0: two blocks in a row, the torch past their end broken.
        assertTrue(new PistonMove(0, 64, 0, 5, true, false, new int[]{1, 64, 0, STONE, 2, 64, 0, STONE},
                new int[]{3, 64, 0}).legacyExact);
        assertTrue(new PistonMove(0, 64, 0, 5, true, false, new int[0]).legacyExact);
        // Retracts: nothing pulled, or the block two in front by a sticky piston.
        assertTrue(new PistonMove(0, 64, 0, 1, false, true, new int[0]).legacyExact);
        assertTrue(new PistonMove(0, 64, 0, 1, false, true, new int[]{0, 66, 0, STONE}).legacyExact);
    }

    @Test
    void movesA17ClientPlaysDifferentlyAreNotExact() {
        // A slime block (stained glass on 1.7) and what it pulls along.
        assertFalse(new PistonMove(0, 64, 0, 5, true, true, new int[]{1, 64, 0, 165 << 4}).legacyExact);
        assertFalse(new PistonMove(0, 64, 0, 5, true, true, new int[]{1, 64, 0, STONE, 1, 65, 0, STONE})
                .legacyExact);
        // A gap in the row, a block broken off the row, two broken.
        assertFalse(new PistonMove(0, 64, 0, 5, true, false, new int[]{2, 64, 0, STONE}).legacyExact);
        assertFalse(new PistonMove(0, 64, 0, 5, true, false, new int[]{1, 64, 0, STONE}, new int[]{1, 65, 0})
                .legacyExact);
        assertFalse(new PistonMove(0, 64, 0, 5, true, false, new int[0], new int[]{1, 64, 0, 2, 64, 0})
                .legacyExact);
        // A sticky pull of more than the one block, a 1.8 block ViaRewind replaces.
        assertFalse(new PistonMove(0, 64, 0, 1, false, true, new int[]{0, 66, 0, STONE, 1, 66, 0, STONE})
                .legacyExact);
        assertFalse(new PistonMove(0, 64, 0, 5, true, false, new int[]{1, 64, 0, 190 << 4}).legacyExact);
    }
}
