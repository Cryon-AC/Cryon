package com.rajozost.anticheat.core.check.speed;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PendingMotionsTest {

    @Test
    void severalInFlightEachKeepTheirTick() {
        PendingMotions m = new PendingMotions();
        assertFalse(m.tick(10));
        m.sent(12);
        m.sent(14);
        assertFalse(m.tick(11), "answered nothing past them yet");
        assertTrue(m.tick(12), "the first may have arrived");
        assertTrue(m.tick(12));
        assertTrue(m.tick(13), "the first has arrived since the last tick");
        assertFalse(m.tick(13));
        assertTrue(m.tick(20), "the second too");
        assertFalse(m.tick(20));
    }

    @Test
    void moreThanFitAreNotForgotten() {
        PendingMotions m = new PendingMotions();
        for (int i = 0; i < 3 * PendingMotions.CAPACITY; i++) {
            m.sent(100 + i);
        }
        long newest = 100 + 3 * PendingMotions.CAPACITY - 1;
        for (long acked = 90; acked <= newest + 1; acked++) {
            assertTrue(m.tick(acked), "one that did not fit may arrive at any tick, at " + acked);
        }
        assertFalse(m.tick(newest + 1));
        m.sent(newest + 5);
        assertFalse(m.tick(newest + 4), "queued again as usual");
        assertTrue(m.tick(newest + 5));
    }
}
