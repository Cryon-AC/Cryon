package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Random;

class DelayDrawsTest {

    private static final long MILLI = 1_000_000L;

    /** What a hand does may depend on everything that came before, only not on the draw. */
    private interface Habit {
        long next(Random r, boolean lastFake, long last);
    }

    private static final Habit[] HABITS = {
            (r, fake, last) -> (long) (Math.max(40D, 260D + 60D * r.nextGaussian()) * MILLI),
            (r, fake, last) -> r.nextInt(3) == 0 ? DelayDraws.NEVER : r.nextInt(1_500) * MILLI,
            (r, fake, last) -> r.nextBoolean() ? DelayDraws.IDLE : r.nextInt(300) * MILLI,
            // It saw that the last ones were look-alikes, and is slow or lazy the next time.
            (r, fake, last) -> fake ? 900L * MILLI : 150L * MILLI,
            (r, fake, last) -> fake ? DelayDraws.NEVER : r.nextInt(500) * MILLI,
            (r, fake, last) -> last == DelayDraws.NEVER ? 100L * MILLI : DelayDraws.NEVER,
    };

    /** The mean of what is won is 1 whatever the hand does, so a report needs a stroke of luck of 1 in a million. */
    @Test
    void noHabitWins() {
        Random r = new Random(1L);
        for (int habit = 0; habit < HABITS.length; habit++) {
            int lucky = 0;
            int runs = 200_000;
            double won = 0D;
            for (int run = 0; run < runs; run++) {
                DelayDraws draws = new DelayDraws();
                double sum = 0D;
                double most = 0D;
                boolean fake = false;
                long delay = 0L;
                for (int window = 0; window < 12; window++) {
                    delay = HABITS[habit].next(r, fake, delay);
                    fake = r.nextBoolean();
                    sum += draws.says(fake, delay);
                    most = Math.max(most, sum);
                }
                won += Math.exp(sum);
                lucky += most >= Math.log(100D) ? 1 : 0;
            }
            assertEquals(1D, won / runs, 0.1D, "habit " + habit);
            assertTrue(lucky <= runs / 100, "habit " + habit + ": " + lucky);
        }
    }

    @Test
    void aModuleWinsSoon() {
        DelayDraws draws = new DelayDraws();
        Random r = new Random(2L);
        double sum = 0D;
        int windows = 0;
        while (sum < Evidence.FIRST) {
            boolean fake = r.nextBoolean();
            sum += draws.says(fake, fake ? 900L * MILLI : (100L + r.nextInt(250)) * MILLI);
            windows++;
        }
        assertTrue(windows <= 32, "" + windows);
        assertTrue(draws.detail("used it").startsWith("used it within 400 ms in "), draws.detail("used it"));
        draws.forget();
        assertEquals(0D, draws.says(true, DelayDraws.IDLE) - new DelayDraws().says(true, DelayDraws.IDLE), 1.0E-12D);
    }
}
