package com.rajozost.anticheat.core.check.xray;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** XRayA on hand-written digs, and how often it speaks against a player who cannot see the ore. */
class XrayChecksTest {

    private static final int FAR = 20;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final XrayChecks checks = new XrayChecks(CheckConfig::defaults, v -> { });
    private long t = 1_000_000_000L;

    XrayChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
    }

    /** {@code n} places in a row, the ore at {@code ore}. */
    private void places(int n, int ore) {
        for (int i = 0; i < n; i++) {
            ctx.serverOreBait(t, ConnectionEvents.ORE_PLACE, i, FAR * i, -50, 0);
        }
        ctx.serverOreBait(t, ConnectionEvents.ORE_DRAWN, ore, FAR * ore, -50, 0);
    }

    private void dig(int x, int y, int z) {
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, y, z, 1, 257, 0);
        t += 500_000_000L;
    }

    @Test
    void whoAlwaysFindsTheOreIsReported() {
        Random random = new Random(1);
        int draws = 0;
        while (checks.failures() == 0L) {
            int ore = random.nextInt(XrayChecks.MOST);
            places(XrayChecks.MOST, ore);
            dig(FAR * ore + 4, -50, 3);
            assertEquals(0, checks.open());
            draws++;
        }
        assertEquals(6, draws);
    }

    @Test
    void aPlaceIsReachedWhileRockStillCoversIt() {
        places(3, 1);
        dig(FAR + 5, -50, 0); // four from the block east of the hole
        dig(FAR, -45, 0);
        dig(FAR, -50, 4);
        assertEquals(7, checks.open());
        dig(3, -53, -3);
        assertEquals(6, checks.open());
        dig(3, -53, -3);
        assertEquals(1L, checks.judged());
        dig(FAR - 3, -46, 3);
        assertEquals(0, checks.open());
        dig(2 * FAR, -50, 0);
        assertEquals(2L, checks.judged());
    }

    @Test
    void whatSomebodyElseOpensSaysNothing() {
        places(4, 2);
        ctx.serverOreBait(t, ConnectionEvents.ORE_OPENED, 0, 0, 0, 0);
        assertEquals(14, checks.open());
        dig(0, -50, 0);
        ctx.serverOreBait(t, ConnectionEvents.ORE_OPENED, 2, 0, 0, 0);
        assertEquals(0, checks.open());
        dig(2 * FAR, -50, 0);
        assertEquals(0L, checks.judged());
        places(4, 2);
        ctx.serverOreBait(t, ConnectionEvents.ORE_OVER, 0, 0, 0, 0);
        dig(2 * FAR, -50, 0);
        assertEquals(0L, checks.judged());
    }

    @Test
    void theLastPlaceLeftSaysNothing() {
        places(1, 0);
        dig(0, -50, 0);
        assertEquals(1L, checks.judged());
        assertEquals(0.0D, checks.evidence());
    }

    /** Whatever its habits, the exponential of what a draw says has a mean of 1. */
    @Test
    void theOddsAreFair() {
        for (int open = 1; open <= XrayChecks.MOST; open++) {
            double chance = 1.0D / open;
            double mean = chance * Math.exp(OreDraw.says(true, open)) + (1.0D - chance) * Math.exp(OreDraw.says(false, open));
            assertEquals(1.0D, mean, 1.0E-9D);
        }
    }

    /** 400,000 places in the order they come: a tunnel, a vein, a hole dug down, all without knowing the draw. */
    @Test
    void whoCannotSeeItIsNotReported() {
        Random random = new Random(2);
        while (checks.judged() < 400_000L) {
            places(XrayChecks.MOST, random.nextInt(XrayChecks.MOST));
            int first = random.nextInt(XrayChecks.MOST);
            int reaches = 1 + random.nextInt(4);
            for (int i = 0; i < reaches; i++) {
                dig(FAR * ((first + i) % XrayChecks.MOST), -50, 0);
            }
        }
        assertEquals(0L, checks.failures(CheckType.XRAY_A));
    }

    @Test
    void minesAfterTenDigsInARow() {
        for (int i = 0; i < 9; i++) {
            dig(1000, 0, i);
        }
        assertFalse(checks.mining(t));
        dig(1000, 0, 9);
        assertTrue(checks.mining(t));
        assertFalse(checks.mining(t + 11_000_000_000L));
    }
}
