package com.rajozost.anticheat.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChanceTest {

    @Test
    void aChanceKnownFromFewLeavesRoomForMore() {
        // Uniform prior: every count from 0 to n is as likely.
        assertEquals(Math.log10(3.0D / 11.0D), Chance.log10BetaBinomial(10, 8, 1.0D, 1.0D), 1e-9);
        assertEquals(0.0D, Chance.log10BetaBinomial(10, 0, 0.5D, 9.5D), 0.0D);
        // Known from a great many it is the binomial, from few far less surprising.
        double known = Chance.log10Binomial(100, 20, 0.05D);
        assertEquals(known, Chance.log10BetaBinomial(100, 20, 5e7, 95e7), 1e-4);
        assertTrue(Chance.log10BetaBinomial(100, 20, 0.5D, 9.5D) > known + 4.0D);
    }
}
