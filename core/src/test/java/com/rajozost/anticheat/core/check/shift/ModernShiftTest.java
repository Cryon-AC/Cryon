package com.rajozost.anticheat.core.check.shift;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ModernClient;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ShiftA on 1.9+ clients: standing still (fewer packets per tick) does not look like clicking faster. */
class ModernShiftTest {

    @Test
    void standingStillIsNoFasterClicking() {
        for (int protocol : ModernClient.RELEASES) {
            ShiftChecks moving = fight(protocol, 0);
            ShiftChecks both = fight(protocol, 3);
            assertEquals(0, both.check().failures(), Protocols.name(protocol));
            double cps = moving.level(ShiftChecks.CLICKS);
            assertTrue(both.samples(ShiftChecks.CLICKS) > ShiftChecks.WARMUP, Protocols.name(protocol));
            assertEquals(cps, both.level(ShiftChecks.CLICKS), 1.0D, Protocols.name(protocol));
        }
    }

    /** A 10 CPS fight; in every other 10 s, {@code still} of 4 ticks without moving or turning. */
    private static ShiftChecks fight(int protocol, int still) {
        ShiftChecks checks = new ShiftChecks(CheckConfig::defaults, v -> { });
        ModernClient c = new ModernClient(protocol, false, 60, 15, 1, checks);
        int next = 0;
        for (int i = 0; i < 12000; i++) {
            c.begin();
            if (--next <= 0) {
                next = Math.max(1, (int) Math.round(2.0D + c.r.nextGaussian() * 0.6D));
                c.attack();
            }
            boolean stands = i / 200 % 2 == 0 && c.r.nextInt(4) < still;
            c.end(stands ? 0.0D : 0.1D, !stands);
        }
        return checks;
    }
}
