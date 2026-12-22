package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StampsTest {

    /** Whatever {@code System.nanoTime()} reads; its origin is arbitrary and it may be negative. */
    @Test
    void neverIsNotLately() {
        long second = 1_000_000_000L;
        long[] clocks = {1L, 123_456_789_000L, Long.MAX_VALUE / 2, Long.MAX_VALUE, 0L, -5L * second};
        for (long now : clocks) {
            assertTrue(now - Stamps.NEVER < second || now < 0, "the plain subtraction is broken for " + now);
            assertFalse(Stamps.within(Stamps.NEVER, now, second), "never, at " + now);
            assertTrue(Stamps.within(now, now, second));
            assertTrue(Stamps.within(now - second + 1, now, second));
            assertFalse(Stamps.within(now - second, now, second));
        }
    }
}
