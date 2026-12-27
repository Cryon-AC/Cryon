package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import org.junit.jupiter.api.Test;

class MinWindowTest {

    /** Rising, falling and mixed values, a few to 250 of them in the span: always the lowest one. */
    @Test
    void theLowestValueOfTheSpan() {
        Random random = new Random(1);
        for (int run = 0; run < 200; run++) {
            int span = 5 + random.nextInt(245);
            int slope = random.nextInt(3) - 1;
            MinWindow window = new MinWindow(span);
            Deque<long[]> all = new ArrayDeque<>();
            for (int t = 0; t < 2_000; t++) {
                long value = (long) slope * t * 10 + random.nextInt(1 + run % 50);
                window.add(t, value);
                all.add(new long[] {t, value});
                while (t - all.peek()[0] > span) {
                    all.poll();
                }
                long lowest = all.stream().mapToLong(v -> v[1]).min().getAsLong();
                assertEquals(lowest, window.min(t), "run " + run + ", " + t);
            }
        }
    }

    /** More rising values than it keeps: the oldest ones are forgotten, not the newest. */
    @Test
    void beyondItsSizeTheOldestIsForgotten() {
        MinWindow window = new MinWindow(1_000);
        for (int t = 0; t < 300; t++) {
            window.add(t, t);
        }
        assertEquals(300 - 256, window.min(300));
    }
}
