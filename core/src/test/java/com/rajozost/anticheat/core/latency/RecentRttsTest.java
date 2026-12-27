package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecentRttsTest {

    @Test
    void nothingIsKnownBeforeTheFirstAnswer() {
        RecentRtts rtts = new RecentRtts();
        assertEquals(-1L, rtts.median());
        assertEquals(-1L, rtts.fastest());
    }

    /** Few different values, so that equal ones are evicted too. */
    @Test
    void followsTheLastAnswersOnly() {
        RecentRtts rtts = new RecentRtts();
        Random random = new Random(1);
        long[] all = new long[1_000];
        for (int i = 0; i < all.length; i++) {
            all[i] = random.nextInt(i < 500 ? 40 : 1_000);
            rtts.add(all[i]);
            long[] last = Arrays.copyOfRange(all, Math.max(0, i + 1 - RecentRtts.SIZE), i + 1);
            Arrays.sort(last);
            assertEquals(last[last.length / 2], rtts.median(), "median after " + (i + 1));
            assertEquals(last[0], rtts.fastest(), "fastest after " + (i + 1));
        }
    }
}
