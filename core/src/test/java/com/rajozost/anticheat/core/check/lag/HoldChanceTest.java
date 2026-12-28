package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.util.Chance;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HoldChanceTest {

    private static final long MS = 1_000_000L;

    /** {@code seconds} out of combat on a line that holds {@code perSecond} times a second for 150 ms and a tail. */
    private static void calm(HoldChance line, Random random, int seconds, double perSecond) {
        for (int i = 0; i < seconds; i++) {
            line.addTime(1.0D, 20.0D, true);
            if (random.nextDouble() < perSecond) {
                line.calmHold(length(random));
            }
        }
    }

    private static long length(Random random) {
        return Math.round((150.0D - 100.0D * Math.log(1.0D - random.nextDouble())) * MS);
    }

    @Test
    void theChanceIsNegativeBinomial() {
        // One success to wait for: geometric. Many: close to Poisson with the same mean (r * (1 - p) / p = 2).
        assertEquals(0.125D, Chance.negativeBinomial(3, 1.0D, 0.5D), 1.0E-12D);
        assertEquals(1.0D, Chance.negativeBinomial(0, 1.0D, 0.5D), 0.0D);
        assertEquals(Chance.poisson(5, 2.0D), Chance.negativeBinomial(5, 20_000.0D, 20_000.0D / 20_002.0D), 1.0E-4D);
    }

    @Test
    void aLineThatHoldsAsMuchInAFightAsOutOfItDoesNotFail() {
        int failed = 0;
        int heavy = 0;
        for (int seed = 0; seed < 500; seed++) {
            Random random = new Random(seed);
            HoldChance line = new HoldChance();
            calm(line, random, 60, 0.15D);
            boolean fails = false;
            boolean much = false;
            for (int second = 60; second < 120; second++) {
                if (random.nextDouble() < 0.15D) {
                    fails |= line.fightHold(second * 1000L * MS, length(random), 0.0D);
                    much |= line.heldMs() >= 1250.0D;
                }
            }
            failed += fails ? 1 : 0;
            heavy += much ? 1 : 0;
        }
        assertTrue(heavy > 50, heavy + " of 500 fights held 1250 ms or more in 10 s");
        assertTrue(failed <= 5, failed + " of 500 fights failed");
    }

    /**
     * A line that loses every 250th packet, on a server that sends twice as many in fights (moves, swings and own
     * transactions; 50 and 94 a second in the live test). A second of calm is not a second of fight there.
     */
    @Test
    void aLineThatLosesPacketsHoldsMoreInAFight() {
        int failed = 0;
        int heavy = 0;
        for (int seed = 0; seed < 500; seed++) {
            Random random = new Random(seed);
            HoldChance line = new HoldChance();
            for (int second = 0; second < 60; second++) {
                line.addTime(1.0D, 50.0D, true);
                if (random.nextDouble() < 0.2D) {
                    line.calmHold(length(random));
                }
            }
            boolean fails = false;
            for (int second = 60; second < 120; second++) {
                line.addTime(1.0D, 100.0D, false);
                if (random.nextDouble() < 0.4D) {
                    fails |= line.fightHold(second * 1000L * MS, length(random), 0.0D);
                    heavy += line.heldMs() >= 1250.0D ? 1 : 0;
                }
            }
            failed += fails ? 1 : 0;
        }
        assertTrue(heavy > 500, heavy + " holds ended 10 s with 1250 ms or more held");
        assertTrue(failed <= 5, failed + " of 500 fights failed");
    }

    @Test
    void holdsOnceASecondInAFightFailWithinTenSeconds() {
        for (double perSecond : new double[]{0.0D, 0.05D}) {
            HoldChance line = new HoldChance();
            calm(line, new Random(1), 60, perSecond);
            int first = -1;
            for (int hold = 1; hold <= 10 && first < 0; hold++) {
                first = line.fightHold((60 + hold) * 1000L * MS, 300 * MS, 0.0D) ? hold : -1;
            }
            assertTrue(first > 0, "a line that holds " + perSecond + " times a second");
        }
    }

    @Test
    void everyFailureStandsOnHoldsOfItsOwn() {
        HoldChance line = new HoldChance();
        calm(line, new Random(1), 60, 0.0D);
        int failed = 0;
        for (int hold = 1; hold <= 30; hold++) {
            if (line.fightHold((60 + hold) * 1000L * MS, 300 * MS, 0.0D)) {
                failed++;
                assertFalse(line.fightHold((60 + hold) * 1000L * MS + 1, 300 * MS, 0.0D));
            }
        }
        assertTrue(failed >= 3 && failed <= 30 / HoldChance.MIN_HOLDS, failed + " failures in 30 holds");
    }

    @Test
    void anUnknownLineIsNotJudged() {
        HoldChance line = new HoldChance();
        calm(line, new Random(1), HoldChance.MIN_CALM_SECONDS - 1, 0.0D);
        for (int hold = 1; hold <= 10; hold++) {
            assertFalse(line.fightHold(hold * 1000L * MS, 500 * MS, 0.0D));
        }
        line.addTime(1.0D, 20.0D, true);
        assertTrue(line.fightHold(11_000L * MS, 500 * MS, 0.0D));
    }
}
