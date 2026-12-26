package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.sim.VanillaTimer;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FreezeDipTest {

    /** Whatever the frame rate and the freezes, vanilla's timer is never slower than the dip, and it ends with it. */
    @Test
    void vanillaIsNeverSlower() {
        for (int seed = 0; seed < 400; seed++) {
            Random random = new Random(seed);
            VanillaTimer timer = new VanillaTimer();
            FreezeDip dip = new FreezeDip(FreezeDip.HELD_NANOS);
            double frame = 1000.0D / (20 + random.nextInt(220));
            double nextFreeze = 3000 + random.nextInt(2000);
            double t = 0;
            while (t < 60_000) {
                double elapsed = frame;
                if (t >= nextFreeze && t < 30_000) {
                    elapsed = 1001 + random.nextInt(random.nextBoolean() ? 1000 : 20_000);
                    nextFreeze = t + elapsed + 500 + random.nextInt(10_000);
                }
                t += elapsed;
                timer.frame(elapsed);
                long nanos = (long) (t * 1e6);
                if (elapsed > 1000) {
                    // The gap between two ticks may be up to 200 ms shorter: uplink jitter.
                    dip.froze(nanos, (long) ((elapsed - 200 * random.nextDouble()) * 1e6));
                }
                // A sync takes one frame more than 1 s, so it lags a little behind the dip's whole seconds.
                assertTrue(1.0D - timer.adjustment() <= dip.share(nanos) + 0.01D, "seed " + seed + " at " + t + " ms: "
                        + timer.adjustment() + " and " + dip.share(nanos));
            }
            assertTrue(dip.share((long) ((t + 30_000) * 1e6)) < 0.002D);
        }
    }

    @Test
    void noFreezeNoDip() {
        FreezeDip dip = new FreezeDip(FreezeDip.HELD_NANOS);
        assertEquals(0.0D, dip.share(5_000_000_000L));
        dip.froze(5_000_000_000L, 1_000_000_000L);
        assertEquals(0.109D, dip.share(7_000_000_000L), 0.001D);
        assertEquals(0.109D * 0.8D, dip.share(8_000_000_000L), 0.001D);
    }
}
