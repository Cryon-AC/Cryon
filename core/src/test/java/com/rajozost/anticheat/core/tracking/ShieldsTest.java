package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShieldsTest {

    private final Shields shields = new Shields();

    @Test
    void aRaiseCountsFromTheAnswerRightBehindIt() {
        shields.set(7, true, 10L);
        shields.tick(9L);
        shields.tick(10L);
        assertEquals(0, shields.ticks(7));
        shields.tick(11L);
        shields.tick(11L);
        assertEquals(2, shields.ticks(7));
        assertEquals(0, shields.ticks(8));
        shields.set(7, false, 13L);
        shields.tick(13L);
        assertEquals(3, shields.ticks(7));
        shields.tick(14L);
        assertEquals(0, shields.ticks(7));
        assertTrue(shields.none());
    }

    @Test
    void theNextRaiseStartsOver() {
        shields.set(7, true, 10L);
        shields.set(7, true, 11L); // told twice
        shields.tick(11L);
        shields.tick(11L);
        shields.set(7, false, 12L);
        shields.set(7, true, 13L);
        shields.tick(12L);
        assertEquals(3, shields.ticks(7));
        shields.tick(14L);
        assertEquals(1, shields.ticks(7));
    }

    @Test
    void moreThanItHoldsAreLeftOut() {
        for (int id = 0; id < 2 * Shields.MOST; id++) {
            shields.set(id, true, 1L);
        }
        shields.tick(2L);
        assertEquals(1, shields.ticks(Shields.MOST - 1));
        assertEquals(0, shields.ticks(Shields.MOST));
        shields.clear();
        assertTrue(shields.none());
    }
}
