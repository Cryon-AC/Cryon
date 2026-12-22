package com.rajozost.anticheat.core.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link HoldRate}: holds that come at the line's own rate never count, holds that come with the fights soon do. */
class HoldRateTest {

    private static final long TICK = 50_000_000L;

    /**
     * Fights of 30 s after 30 s of calm, with holds at random at these rates (per second).
     *
     * @return fighting seconds until the holds in fights are more than the line's, -1 if never within {@code minutes}
     */
    private static int seconds(long seed, double calmRate, double fightRate, int minutes) {
        Random r = new Random(seed * 7919L);
        HoldRate rate = new HoldRate();
        int fighting = 0;
        for (int tick = 0; tick < minutes * 1200; tick++) {
            boolean calm = tick / 600 % 2 == 0;
            fighting += calm ? 0 : 1;
            rate.onTick(tick * TICK, calm, r.nextDouble() < (calm ? calmRate : fightRate) / 20.0D);
            if (rate.oftenerThanLine()) {
                return fighting / 20;
            }
        }
        return -1;
    }

    @Test
    void aLineAtItsOwnRateIsNotOftener() {
        for (double perSecond : new double[]{0.003, 0.02, 0.05, 0.1, 0.2, 0.5}) {
            int found = 0;
            for (long seed = 1; seed <= 1000; seed++) {
                found += seconds(seed, perSecond, perSecond, 20) >= 0 ? 1 : 0;
            }
            assertTrue(found <= 2, perSecond + " per second: " + found + " of 1000");
        }
    }

    @Test
    void holdsInFightsOnlyAreFoundWithinMinutes() {
        for (double[] want : new double[][]{{2.0, 10}, {0.6, 60}, {0.3, 180}}) {
            for (long seed = 1; seed <= 200; seed++) {
                int s = seconds(seed, 0.0, want[0], 20);
                assertTrue(s >= 0 && s <= want[1], want[0] + " per second, seed " + seed + ": " + s + " s");
            }
        }
    }

    /** LagRange holds once a second from when an opponent is near, 4 s before the first hit: not the line's rate. */
    @Test
    void holdsRightBeforeTheFirstHitAreNotTheLines() {
        HoldRate rate = new HoldRate();
        int fighting = 0;
        for (int tick = 0; tick < 2400 && !rate.oftenerThanLine(); tick++) {
            boolean calm = tick < 80;
            fighting += calm ? 0 : 1;
            rate.onTick(tick * TICK, calm, tick % 20 == 10);
        }
        assertTrue(rate.oftenerThanLine() && fighting <= 25 * 20, fighting / 20 + " s");
    }

    /** One pause that flaps begins several holds: one of them counts. */
    @Test
    void aFlappingPauseCountsOnce() {
        HoldRate rate = new HoldRate();
        long now = 0;
        for (int i = 0; i < 1200; i++, now += TICK) {
            rate.onTick(now, true, false);
        }
        for (int i = 0; i < 8; i++, now += TICK) {
            rate.onTick(now, false, i % 2 == 0);
        }
        assertEquals(false, rate.oftenerThanLine());
    }
}
