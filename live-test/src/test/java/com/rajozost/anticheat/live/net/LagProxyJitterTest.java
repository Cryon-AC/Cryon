package com.rajozost.anticheat.live.net;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link LagProxy.Jitter}: a line does not get slower because more is sent over it. */
class LagProxyJitterTest {

    private static final long TICK = 50_000_000L;
    private static final int TICKS = 20_000;

    /** How late the last of {@code packets} written within 10 ms arrives on average, in ms, over a line with +-15 ms. */
    private static double lateness(int packets) {
        LagProxy.Jitter jitter = new LagProxy.Jitter(new Random(478), 15);
        long due = Long.MIN_VALUE;
        double sum = 0.0D;
        for (int t = 0; t < TICKS; t++) {
            long tick = t * TICK;
            for (int i = 0; i < packets; i++) {
                long now = tick + 10_000_000L * i / packets;
                due = Math.max(due, now + jitter.at(now));
            }
            sum += due - (tick + 10_000_000L * (packets - 1) / packets);
        }
        return sum / TICKS / 1.0E6D;
    }

    @Test
    void aTickOfManyPacketsArrivesNoLaterThanOneOfFew() {
        double few = lateness(1);
        assertEquals(0.0D, few, 0.3D);
        assertEquals(few, lateness(3), 1.0E-6D);
        assertEquals(few, lateness(12), 1.0E-6D);
    }

    @Test
    void everyTickHasItsOwnDelay() {
        LagProxy.Jitter jitter = new LagProxy.Jitter(new Random(1), 15);
        int changes = 0;
        long last = jitter.at(0L);
        for (int t = 1; t < TICKS; t++) {
            long now = jitter.at(t * TICK);
            assertTrue(Math.abs(now) <= 15_000_000L);
            changes += now != last ? 1 : 0;
            last = now;
        }
        assertEquals(TICKS - 1, changes);
    }
}
