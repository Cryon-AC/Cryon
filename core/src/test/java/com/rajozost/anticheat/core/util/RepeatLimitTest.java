package com.rajozost.anticheat.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RepeatLimitTest {

    private static final long TICK = 50_000_000L;
    private static final long SECOND = 1_000_000_000L;

    @Test
    void aFloodIsCutToTheBurstAndOnePerInterval() {
        for (long start : new long[]{0L, -5L * SECOND, Long.MAX_VALUE - 30L * SECOND}) {
            RepeatLimit limit = new RepeatLimit(2, 10, 3L * SECOND);
            int said = 0;
            int told = 0;
            for (int tick = 0; tick < 1200; tick++) {
                int held = limit.take(1, start + tick * TICK);
                if (held >= 0) {
                    said++;
                    told += held;
                }
            }
            assertEquals(10 + 19, said, "one minute at 20 a second");
            assertEquals(1200, said + told + limit.takeHeld(1), "every one is counted");
            assertEquals(0, limit.takeHeld(1));
            assertEquals(0, limit.take(0, start), "another key has its own burst");
        }
    }

    @Test
    void slowRepeatsAndTheOnesAfterAPauseAllPass() {
        RepeatLimit limit = new RepeatLimit(1, 10, 3L * SECOND);
        for (int i = 0; i < 100; i++) {
            assertEquals(0, limit.take(0, i * 3L * SECOND));
        }
        long later = 1000L * SECOND;
        for (int i = 0; i < 10; i++) {
            assertEquals(0, limit.take(0, later + i));
        }
        assertEquals(-1, limit.take(0, later + 10L));
    }
}
