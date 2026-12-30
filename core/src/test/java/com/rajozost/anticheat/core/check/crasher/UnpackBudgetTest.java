package com.rajozost.anticheat.core.check.crasher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** CrasherH's budget: what a legit client sends at its very most fits, what freezes a network thread does not. */
class UnpackBudgetTest {

    private static final long MS = 1_000_000L;
    /** The largest book the 1.8.9 editor makes, unpacked. */
    private static final int BOOK = 39_000;

    private final UnpackBudget budget = new UnpackBudget();

    @Test
    void holdingTheLargestBookPasses() {
        // Two placements every 4 ticks with the use key held, for ten minutes.
        for (long at = 0; at < 600_000L; at += 100L) {
            assertTrue(budget.take(at * MS, BOOK, 0.0D), "after " + at + " ms");
        }
    }

    @Test
    void whatAStallHeldBackPasses() {
        // 30 s at 150 packets a second, with ten of the largest books, arrive at once.
        for (int i = 0; i < 4_500; i++) {
            assertTrue(budget.take(0L, i % 450 == 0 ? BOOK : 30, 0.0D), "packet " + i);
        }
    }

    @Test
    void largeItemsFail() {
        int passed = 0;
        while (budget.take(passed * 5L * MS, 175_000, 0.0D)) {
            passed++;
        }
        assertTrue(passed <= 12, passed + " passed");
    }

    @Test
    void aFloodOfTinyPacketsFails() {
        boolean failed = false;
        for (int i = 0; i < 180_000 && !failed; i++) { // 60,000 a second
            failed = !budget.take(i * MS / 60L, 3, 0.0D);
        }
        assertTrue(failed);
    }

    @Test
    void marginRaisesTheRate() {
        while (budget.take(0L, 100_000, 0.0D)) {
            // spends the burst
        }
        assertFalse(budget.take(1_000L * MS, 1_000_000, 0.0D));
        assertTrue(new UnpackBudget().take(0L, 1_000_000, 500.0D));
    }
}
