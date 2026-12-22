package com.rajozost.anticheat.core.punish;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EscalationTest {

    private static final long[] STEPS = {60L, 1440L, 0L};

    @Test
    void nthBanTakesTheNthStepAndTheLastForever() {
        assertEquals(60L, Escalation.minutes(STEPS, 0, 30L));
        assertEquals(1440L, Escalation.minutes(STEPS, 1, 30L));
        assertEquals(0L, Escalation.minutes(STEPS, 2, 30L), "permanent");
        assertEquals(0L, Escalation.minutes(STEPS, 50, 30L));
        assertEquals(0L, Escalation.minutes(STEPS, Integer.MAX_VALUE, 30L));
    }

    @Test
    void negativeCountsStartAtTheFirstStep() {
        assertEquals(60L, Escalation.minutes(STEPS, -1, 30L));
        assertEquals(60L, Escalation.minutes(STEPS, Integer.MIN_VALUE, 30L));
    }

    @Test
    void noStepsFallBack() {
        assertEquals(30L, Escalation.minutes(null, 3, 30L));
        assertEquals(30L, Escalation.minutes(new long[0], 3, 30L));
        assertEquals(0L, Escalation.minutes(null, 3, -5L), "negative fallback is permanent, never negative");
    }

    @Test
    void negativeStepIsNeverNegative() {
        assertEquals(0L, Escalation.minutes(new long[]{-10L}, 0, 30L));
    }
}
