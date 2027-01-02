package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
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

    /** One of several is real: whichever a hand takes, and whenever, that is worth nothing on average either. */
    @Test
    void takingOneOfSeveralWinsNothing() {
        Random r = new Random(3L);
        for (int hotbar = 1; hotbar <= 3; hotbar++) {
            for (int habit = 0; habit < 3; habit++) {
                double won = 0D;
                int runs = 200_000;
                int ways = hotbar + 1; // the others are out of a hand's reach
                for (int run = 0; run < runs; run++) {
                    DelayDraws draws = new DelayDraws();
                    double sum = 0D;
                    int last = 0;
                    for (int window = 0; window < 5; window++) {
                        int takes = habit == 0 ? 0 : habit == 1 ? r.nextInt(hotbar) : last % hotbar;
                        int real = r.nextInt(ways);
                        boolean acts = habit != 1 || r.nextInt(4) != 0;
                        sum += draws.says(acts && takes == real, acts ? 1D / ways : 0D, real == hotbar, 1D / ways, false,
                                acts ? (150L + r.nextInt(400)) * MILLI : DelayDraws.NEVER);
                        last = real;
                    }
                    won += Math.exp(sum);
                }
                assertEquals(1D, won / runs, 0.15D, hotbar + " slots, habit " + habit);
            }
        }
    }

    @Test
    void theMoreThereAreTheSoonerAModuleWins() {
        int[] windows = new int[4];
        for (int ways = 2; ways <= 4; ways++) {
            DelayDraws draws = new DelayDraws();
            for (double sum = 0D; sum < Evidence.FIRST; windows[ways - 1]++) {
                sum += draws.says(true, 1D / ways, false, 0D, false, 200L * MILLI);
            }
            assertTrue(draws.evidence() == 0D, "says alone adds nothing");
            assertTrue(draws.detail("took one").contains(windows[ways - 1] + " of " + windows[ways - 1] + " times"),
                    draws.detail("took one"));
        }
        assertTrue(windows[1] <= 26 && windows[2] <= 17 && windows[3] <= 14, Arrays.toString(windows));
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
        assertTrue(draws.detail("used it").startsWith("used it within 400 ms only where "), draws.detail("used it"));
        draws.forget();
        assertEquals(0D, draws.says(true, DelayDraws.IDLE) - new DelayDraws().says(true, DelayDraws.IDLE), 1.0E-12D);
    }
}
