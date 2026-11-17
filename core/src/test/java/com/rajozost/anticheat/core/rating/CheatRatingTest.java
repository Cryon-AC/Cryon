package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheatRatingTest {

    private static final long S = 1_000_000_000L;
    private static final long HALF_LIFE = 300 * S;

    @Test
    void repeatedHighReachIsAlmostCertain() {
        CheatRating r = new CheatRating();
        int p = 0;
        for (int i = 0; i < 8; i++) {
            p = r.record(CheckType.REACH_A, i >= 2, Severity.HIGH, 1.0D, i * S, HALF_LIFE);
        }
        assertTrue(p >= 95, "rating " + p);
        assertTrue(r.breakdown(8 * S, HALF_LIFE).startsWith("Reach "));
    }

    @Test
    void singleBorderFlagStaysClean() {
        CheatRating r = new CheatRating();
        int p = r.record(CheckType.TIMER_A, false, Severity.BORDER, 1.0D, 0, HALF_LIFE);
        assertTrue(p < 5, "rating " + p);
        assertEquals("ren", CheatRating.verdict(p));
    }

    @Test
    void weakCheckNeverPassesItsCapAlone() {
        CheatRating r = new CheatRating();
        int p = 0;
        for (int i = 0; i < 200; i++) {
            p = r.record(CheckType.BLINK_A, true, Severity.HIGH, 1.0D, i * S / 10, HALF_LIFE);
        }
        assertEquals(60, p);
    }

    @Test
    void laggingConnectionDiscountsBlink() {
        CheatRating clean = new CheatRating();
        CheatRating lagged = new CheatRating();
        int a = 0;
        int b = 0;
        for (int i = 0; i < 4; i++) {
            a = clean.record(CheckType.BLINK_A, true, Severity.MEDIUM, 1.0D, i * S, HALF_LIFE);
            b = lagged.record(CheckType.BLINK_A, true, Severity.MEDIUM, 0.25D, i * S, HALF_LIFE);
        }
        assertTrue(b < a / 2, a + " vs " + b);
    }

    @Test
    void ratingHalvesEvidenceOverTime() {
        CheatRating r = new CheatRating();
        int p = r.record(CheckType.REACH_A, true, Severity.HIGH, 1.0D, 0, HALF_LIFE);
        int later = r.percent(10 * HALF_LIFE, HALF_LIFE);
        assertTrue(later < p / 10, p + " -> " + later);
        assertTrue(r.negligible(40 * HALF_LIFE, HALF_LIFE));
    }

    @Test
    void familiesCombine() {
        CheatRating r = new CheatRating();
        int reach = r.record(CheckType.REACH_A, true, Severity.MEDIUM, 1.0D, 0, HALF_LIFE);
        int both = r.record(CheckType.KILLAURA_A, true, Severity.HIGH, 1.0D, 0, HALF_LIFE);
        assertTrue(both > reach);
    }

    @Test
    void risenTierOncePerTier() {
        CheatRating r = new CheatRating();
        assertEquals(50, r.risenTier(55));
        assertEquals(0, r.risenTier(60));
        assertEquals(95, r.risenTier(97));
        assertEquals(0, r.risenTier(40));
        assertEquals(50, r.risenTier(51));
    }

    @Test
    void timerSpeedFromFlagRate() {
        CheatRating fast = new CheatRating();
        double speed = 0;
        // 2.0x timer: one extra tick per 50 ms, every one fails.
        for (int i = 0; i < 100; i++) {
            speed = fast.timerSpeed(CheckType.TIMER_A, i * 50_000_000L);
        }
        assertEquals(2.0D, speed, 0.1D);
        assertEquals(Severity.HIGH, Severity.of(CheckType.TIMER_A, 1.0D, true, speed));
        CheatRating slight = new CheatRating();
        // A lone flag after a quiet spell: about 1.02x, within error.
        speed = slight.timerSpeed(CheckType.TIMER_A, 0);
        assertTrue(speed < 1.03D, "speed " + speed);
        assertEquals(Severity.BORDER, Severity.of(CheckType.TIMER_A, 1.0D, false, speed));
        CheatRating slow = new CheatRating();
        for (int i = 0; i < 40; i++) {
            speed = slow.timerSpeed(CheckType.TIMER_B, i * 100_000_000L);
        }
        assertEquals(0.5D, speed, 0.05D);
    }

    @Test
    void severityScalesWithMagnitude() {
        assertEquals(Severity.BORDER, Severity.of(CheckType.REACH_A, 0.01D, false, 0));
        assertEquals(Severity.LOW, Severity.of(CheckType.REACH_A, 0.05D, false, 0));
        assertEquals(Severity.MEDIUM, Severity.of(CheckType.REACH_A, 0.15D, false, 0));
        assertEquals(Severity.HIGH, Severity.of(CheckType.REACH_A, 1.0D, false, 0));
        assertEquals(Severity.HIGH, Severity.of(CheckType.KILLAURA_A, 1.0D, true, 0));
        assertEquals(Severity.MEDIUM, Severity.of(CheckType.KILLAURA_A, 1.0D, false, 0));
    }

    @Test
    void linkQualityFromTransactions() {
        LatencyTracker lat = new LatencyTracker();
        long now = 0;
        short id = -1;
        // A calm 50 ms connection.
        for (int i = 0; i < 40; i++) {
            lat.onTransactionSent(id, now);
            lat.onTransactionAck(id, now + 50_000_000L);
            id--;
            now += 50_000_000L;
        }
        assertEquals(LinkQuality.State.STABLE, LinkQuality.state(lat, now));
        assertEquals(1.0D, LinkQuality.factor(CheckType.BLINK_A, lat, now));
        // Three separate 400 ms spikes, seconds apart.
        for (int k = 0; k < 3; k++) {
            now += 5 * S;
            lat.onTransactionSent(id, now);
            lat.onTransactionAck(id, now + 400_000_000L);
            id--;
            for (int i = 0; i < 10; i++) {
                now += 50_000_000L;
                lat.onTransactionSent(id, now);
                lat.onTransactionAck(id, now + 50_000_000L);
                id--;
            }
        }
        assertEquals(LinkQuality.State.LAGGING, LinkQuality.state(lat, now));
        assertTrue(lat.recentSpikes(now) > 2.5D);
        assertEquals(0.5D, LinkQuality.factor(CheckType.BLINK_A, lat, now));
        assertEquals(1.0D, LinkQuality.factor(CheckType.REACH_A, lat, now));
        now += 10 * S;
        assertEquals(LinkQuality.State.UNSTABLE, LinkQuality.state(lat, now));
        // The connection is not answering now.
        lat.onTransactionSent(id, now);
        assertTrue(lat.stalled(now + 500_000_000L));
    }
}
