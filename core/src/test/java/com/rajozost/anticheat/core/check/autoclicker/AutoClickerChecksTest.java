package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoClickerChecksTest {

    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
    private long nanos;

    AutoClickerChecksTest() {
        ctx.addTickListener(checks);
    }

    private void tick() {
        nanos += TICK;
        ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
    }

    /** {@code pattern[i]} clicks in tick i, repeated for {@code ticks} ticks. */
    private void click(int[] pattern, int ticks) {
        for (int i = 0; i < ticks; i++) {
            for (int c = 0; c < pattern[i % pattern.length]; c++) {
                ctx.clientSwing(nanos);
            }
            tick();
        }
    }

    @Test
    void humanRateNeverFails() {
        // 14 clicks per second with double clicks mixed in.
        click(new int[]{1, 0, 2, 0, 1, 1, 0, 1, 0, 2, 0, 1, 0, 1, 0, 1, 0, 1, 1, 1}, 2_000);
        assertEquals(14.0D, checks.maxWindowCps(), 1e-9);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
    }

    @Test
    void shortBurstAveragesOut() {
        click(new int[]{0, 1}, 200);
        // One second at 40 clicks per second, then back to 10.
        click(new int[]{2}, 20);
        click(new int[]{0, 1}, 200);
        assertEquals(40, checks.maxSecondClicks());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
    }

    @Test
    void sustainedHighRateIsConfirmed() {
        click(new int[]{1, 1, 1, 2}, 400);
        assertEquals(25.0D, checks.maxWindowCps(), 1e-9);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_A) > 0);
    }

    @Test
    void diggingAndPlacingSwingsAreNotClicks() {
        for (int i = 0; i < 400; i++) {
            if (i % 8 == 0) {
                ctx.clientDigging(nanos, 0);
            } else if (i % 8 == 3) {
                ctx.clientDigging(nanos, 2);
            }
            // Holding the button on blocks: break, blockHitDelay, next block; it swings every tick.
            ctx.clientSwing(nanos);
            ctx.clientSwing(nanos);
            if (i % 2 == 0) {
                ctx.clientBlockPlace(nanos, 1);
                ctx.clientSwing(nanos);
            }
            tick();
        }
        assertEquals(0, checks.clicks());
    }
}
