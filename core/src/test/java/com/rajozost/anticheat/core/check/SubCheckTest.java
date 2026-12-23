package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubCheckTest {

    private static final CheckSettings S = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);

    @Test
    void nanWeightCountsAsAFullFailureAndNeverDisablesTheCheck() {
        List<Violation> seen = new ArrayList<>();
        SubCheck c = new SubCheck(CheckType.REACH_A);
        UUID id = UUID.randomUUID();
        c.fail(id, "p", 0L, S, seen::add, Double.NaN, "0/0 magnitude");
        assertEquals(2.0D, c.buffer());
        c.failWeighted(id, "p", 0L, S, seen::add, Double.NaN, 1.0D, "0/0 weight");
        assertEquals(4.0D, c.buffer());
        assertTrue(seen.get(1).confirmed);
        c.pass(S);
        assertEquals(3.5D, c.buffer());
        assertTrue(c.failQuietly(S, Double.NaN));
        assertEquals(5.0D, c.buffer(), "capped at 2 * threshold");
    }

    @Test
    void weightCapAndConfirmation() {
        List<Violation> seen = new ArrayList<>();
        SubCheck c = new SubCheck(CheckType.REACH_A);
        UUID id = UUID.randomUUID();
        c.fail(id, "p", 0L, S, seen::add, 0.125D, "half weight");
        assertEquals(1.5D, c.buffer());
        assertFalse(seen.get(0).confirmed);
        c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        assertEquals(3.5D, c.buffer());
        assertTrue(seen.get(1).confirmed);
        for (int i = 0; i < 5; i++) {
            c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        }
        assertEquals(5.0D, c.buffer(), "capped at 2 * threshold");
        assertEquals(7L, c.failures());
        assertEquals(6, c.violations());
        assertEquals(7, seen.get(6).count);
        for (int i = 0; i < 20; i++) {
            c.pass(S);
        }
        assertEquals(0.0D, c.buffer());
    }

    @Test
    void manyPassesAtOnce() {
        UUID id = UUID.randomUUID();
        CheckSettings small = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);
        SubCheck bulk = new SubCheck(CheckType.TIMER_C);
        SubCheck single = new SubCheck(CheckType.TIMER_C);
        bulk.failWeighted(id, "p", 0L, small, v -> { }, 2.0D, 1.0D, "x");
        single.failWeighted(id, "p", 0L, small, v -> { }, 2.0D, 1.0D, "x");
        bulk.pass(small, 300L);
        for (int i = 0; i < 300; i++) {
            single.pass(small);
        }
        assertEquals(1.4D, bulk.buffer(), 1e-9);
        assertEquals(single.buffer(), bulk.buffer(), 1e-9, "the same as one pass at a time");
        bulk.pass(small, 0L);
        bulk.pass(small, -5L);
        assertEquals(1.4D, bulk.buffer(), 1e-9, "no events, no decay");
        bulk.pass(small, Long.MAX_VALUE);
        assertEquals(0.0D, bulk.buffer(), "never below 0");

        CheckSettings none = new CheckSettings(true, true, 2.5D, 0.0D, 0.0D);
        SubCheck kept = new SubCheck(CheckType.TIMER_C);
        kept.failWeighted(id, "p", 0L, none, v -> { }, 2.0D, 1.0D, "x");
        kept.pass(none, Long.MAX_VALUE);
        assertEquals(2.0D, kept.buffer(), "decay 0 keeps the buffer, in one step");
    }
}
