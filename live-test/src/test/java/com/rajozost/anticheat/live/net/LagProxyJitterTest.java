package com.rajozost.anticheat.live.net;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link LagProxy.Jitter}: a line does not get slower because more is sent over it. */
class LagProxyJitterTest {

    private static final long TICK = 50_000_000L;
    private static final int TICKS = 20_000;
    private static final long START = 9_000_000_000_000L;

    /**
     * When the first packet of every tick arrives over a line with +-35 ms, with {@code more} packets after it, the last
     * 40 ms into the tick.
     */
    private static long[] arrivals(int more) {
        // Loss is drawn by the line itself, so the jitter has the random numbers for itself here.
        LagProxy.Jitter jitter = new LagProxy.Jitter(new Random(478), 35);
        long[] arrivals = new long[TICKS];
        long due = Long.MIN_VALUE;
        for (int t = 0; t < TICKS; t++) {
            for (int i = 0; i <= more; i++) {
                long now = START + t * TICK + (i == 0 ? 0L : 40_000_000L * i / more);
                due = Math.max(due, now + jitter.at(now));
                if (i == 0) {
                    arrivals[t] = due;
                }
            }
        }
        return arrivals;
    }

    /** A fight sends more than calm, also between the ticks. */
    @Test
    void aBusyLineIsNoSlower() {
        long[] calm = arrivals(0);
        assertArrayEquals(calm, arrivals(1));
        assertArrayEquals(calm, arrivals(3));
        assertArrayEquals(calm, arrivals(12));
    }

    @Test
    void everyTickHasItsOwnDelay() {
        LagProxy.Jitter jitter = new LagProxy.Jitter(new Random(1), 15);
        int changes = 0;
        long last = jitter.at(START);
        assertTrue(Math.abs(last) <= 15_000_000L);
        for (int t = 1; t < TICKS; t++) {
            long now = jitter.at(START + t * TICK + 40_000_000L);
            assertTrue(Math.abs(now) <= 15_000_000L);
            changes += now != last ? 1 : 0;
            last = now;
        }
        assertEquals(TICKS - 1, changes);
    }
}
