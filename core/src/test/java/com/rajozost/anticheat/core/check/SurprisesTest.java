package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.function.IntUnaryOperator;

class SurprisesTest {

    private static final long TICK = 50_000_000L;

    /** A hand that acts when {@code next} says, in ticks since it could; what that is to a deal at a moment it cannot see. */
    private static int answer(Random r, int acts) {
        int dealt = r.nextInt(Surprises.SPAN);
        return acts < dealt ? Surprises.EARLY : acts - dealt < Surprises.LONGEST ? acts - dealt : Surprises.NEVER;
    }

    /** Deals until the first report; {@code most} if there is none. */
    private static int until(int most, IntUnaryOperator answers, long nanosPerTick) {
        Surprises test = new Surprises();
        for (int i = 1; i <= most; i++) {
            int after = answers.applyAsInt(i);
            if (test.deal(after, after * nanosPerTick) > 0) {
                return i;
            }
        }
        return most;
    }

    /** However it plays, and whatever it learned from the deals before. */
    @Test
    void whoCannotSeeItIsNotReported() {
        int[] last = new int[1];
        for (int habit = 0; habit < 5; habit++) {
            int kind = habit;
            Random r = new Random(habit);
            assertEquals(100_000, until(100_000, i -> last[0] = answer(r, kind == 0 ? 0 : kind == 1 ? 12
                    : kind == 2 ? Surprises.SPAN : kind == 3 ? r.nextInt(30) : last[0] < 0 ? 19 : 3), TICK), "habit " + kind);
        }
    }

    /** A mod tells it: it needs its time, and that is never the same twice. */
    @Test
    void whoIsToldIsNotReported() {
        Random r = new Random(1L);
        for (double heeds : new double[] {0.5D, 0.7D}) {
            assertEquals(20_000, until(20_000, i -> r.nextDouble() >= heeds ? Surprises.NEVER
                    : Math.max(3, (int) Math.round((210D + 30D * r.nextGaussian()) / 50D)), TICK), "heeds " + heeds);
        }
    }

    @Test
    void programsAreReportedSoon() {
        Random r = new Random(2L);
        assertEquals(7, until(100, i -> 0, TICK));
        assertEquals(7, until(100, i -> 2, TICK));
        assertEquals(16, until(100, i -> 5, TICK));
        assertTrue(until(100, i -> r.nextInt(3), TICK) <= 14);
        assertTrue(until(100, i -> 3 + r.nextInt(8), TICK) <= 42);
    }

    /** Two ticks may be a long time for a client that stands still, and then a hand can do it. */
    @Test
    void fastIsMeasuredInTimeToo() {
        assertEquals(7, until(100, i -> 2, 60_000_000L));
        assertTrue(until(100, i -> 2, 100_000_000L) > 12);
    }

    @Test
    void asksOnlyWhileThereIsAnAnswer() {
        Surprises test = new Surprises();
        assertFalse(test.undecided());
        test.deal(4, 4L * TICK);
        assertTrue(test.undecided());
        test.deal(Surprises.NEVER, 0L);
        assertFalse(test.undecided());
        assertEquals(2L, test.deals());
    }

    @Test
    void everyMomentIsDrawn() {
        int[] drawn = new int[Surprises.SPAN];
        for (long i = 0L; i < 100_000L; i++) {
            drawn[Surprises.draw(987_654_321L + i * 50_000_123L)]++;
        }
        for (int ticks = 0; ticks < Surprises.SPAN; ticks++) {
            assertEquals(100_000D / Surprises.SPAN, drawn[ticks], 500D, "" + ticks);
        }
    }
}
