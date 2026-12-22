package com.rajozost.anticheat.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BinomialTailTest {

    @Test
    void knownTails() {
        assertEquals(20.0D * Math.log10(0.5D), BinomialTail.log10(20, 20, 0.5D), 1e-9);
        assertEquals(0.0D, BinomialTail.log10(20, 0, 0.5D), 1e-12);
        assertEquals(Math.log10(0.75D), BinomialTail.log10(2, 1, 0.5D), 1e-9);
    }

    @Test
    void certainAndImpossibleRates() {
        assertEquals(0.0D, BinomialTail.log10(10, 3, 1.0D), 0.0D);
        assertEquals(Double.NEGATIVE_INFINITY, BinomialTail.log10(10, 3, 0.0D), 0.0D);
    }

    @Test
    void windowsBeyondTheTableContinueIt() {
        // Halfway up a fair coin the tail stays near one half, on both sides of the table's end.
        for (int n = 100; n <= 160; n += 2) {
            double p = Math.pow(10.0D, BinomialTail.log10(n, n / 2, 0.5D));
            assertTrue(p > 0.5D && p < 0.55D, n + ": " + p);
        }
    }
}
