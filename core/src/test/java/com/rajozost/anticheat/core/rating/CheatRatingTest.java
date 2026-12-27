package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheatRatingTest {

    private static final long S = 1_000_000_000L;
    private static final long HALF_LIFE = 300 * S;

    private static int flags(CheatRating r, CheckType type, int n, Severity sev, double link, long from) {
        int p = 0;
        for (int i = 0; i < n; i++) {
            p = r.record(type, i >= 2, CheckProfile.flagTrust(type, sev, i >= 2, link), from + i * S, HALF_LIFE);
        }
        return p;
    }

    @Test
    void oneFamilyAloneNeverReachesNinety() {
        CheatRating r = new CheatRating();
        int p = flags(r, CheckType.REACH_A, 200, Severity.HIGH, 1.0D, 0);
        assertEquals(75, p);
        assertTrue(r.breakdown(200 * S, HALF_LIFE).startsWith("Reach "));
    }

    @Test
    void twoProvenFamiliesAgreeingGoHigh() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 20, Severity.HIGH, 1.0D, 0);
        int p = flags(r, CheckType.KILLAURA_A, 20, Severity.HIGH, 1.0D, 20 * S);
        assertTrue(p >= 90, "rating " + p);
    }

    @Test
    void checksOfTheTargetsPositionAreOneProof() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 200, Severity.HIGH, 1.0D, 0);
        flags(r, CheckType.HITBOX_A, 200, Severity.HIGH, 1.0D, 0);
        assertEquals(75, flags(r, CheckType.MISPLACE_B, 200, Severity.HIGH, 1.0D, 0));
        // Another measured family is still independent of them.
        assertTrue(flags(r, CheckType.TIMER_A, 20, Severity.HIGH, 1.0D, 200 * S) >= 90);
    }

    @Test
    void testChecksStayBelowHalf() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.KILLAURA_E, 300, Severity.HIGH, 1.0D, 0);
        flags(r, CheckType.BADPACKETS_F, 300, Severity.HIGH, 1.0D, 0);
        int p = flags(r, CheckType.PREDICTION_A, 300, Severity.HIGH, 1.0D, 0);
        assertTrue(p <= 50, "rating " + p);
        assertTrue(r.breakdown(300 * S, HALF_LIFE).contains("[test]"));
    }

    @Test
    void flagTrust() {
        // A clear, confirmed reach on a stable connection: near proof.
        assertEquals(0.95D, CheckProfile.flagTrust(CheckType.REACH_A, Severity.HIGH, true, 1.0D), 1e-9);
        // The version a player joined with is no evidence.
        assertEquals(0.0D, CheckProfile.flagTrust(CheckType.CLIENT_E, Severity.HIGH, true, 1.0D));
        // A border flag: likely measurement error.
        assertTrue(CheckProfile.flagTrust(CheckType.TIMER_A, Severity.BORDER, false, 1.0D) < 0.25D);
        // A test check (KillAuraE) can never be trusted much.
        assertTrue(CheckProfile.flagTrust(CheckType.KILLAURA_E, Severity.HIGH, true, 1.0D) <= 0.4D);
        assertEquals(Severity.MEDIUM, Severity.of(CheckType.KILLAURA_E, 1.0D, true, 0));
        // Blink on a lagging connection.
        assertTrue(CheckProfile.flagTrust(CheckType.BLINK_B, Severity.HIGH, true, 0.25D) <= 0.2D);
        // Backtrack counts as lag-sensitive (bad downlink).
        assertTrue(CheckProfile.lagSensitive(CheckType.BACKTRACK_B));
        assertTrue(CheckProfile.flagTrust(CheckType.BACKTRACK_B, Severity.HIGH, true, 1.0D) < 0.7D);
    }

    @Test
    void singleBorderFlagStaysClean() {
        CheatRating r = new CheatRating();
        int p = r.record(CheckType.TIMER_A, false,
                CheckProfile.flagTrust(CheckType.TIMER_A, Severity.BORDER, false, 1.0D), 0, HALF_LIFE);
        assertTrue(p < 5, "rating " + p);
        assertEquals("clean", CheatRating.verdict(p));
    }

    @Test
    void laggingConnectionDiscountsBlink() {
        int a = flags(new CheatRating(), CheckType.BLINK_B, 6, Severity.MEDIUM, 1.0D, 0);
        int b = flags(new CheatRating(), CheckType.BLINK_B, 6, Severity.MEDIUM, 0.25D, 0);
        assertTrue(b < a / 2, a + " vs " + b);
    }

    @Test
    void ratingHalvesEvidenceOverTime() {
        CheatRating r = new CheatRating();
        int p = flags(r, CheckType.REACH_A, 5, Severity.HIGH, 1.0D, 0);
        int later = r.percent(10 * HALF_LIFE, HALF_LIFE);
        assertTrue(later < p / 10, p + " -> " + later);
        assertTrue(r.negligible(40 * HALF_LIFE, HALF_LIFE));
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
        assertEquals(1.0D, LinkQuality.factor(CheckType.FAKELAG_A, lat, now));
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
        assertTrue(lat.smoothed().recentSpikes(now) > 2.5D);
        assertEquals(0.5D, LinkQuality.factor(CheckType.FAKELAG_A, lat, now));
        assertEquals(1.0D, LinkQuality.factor(CheckType.REACH_A, lat, now));
        now += 10 * S;
        assertEquals(LinkQuality.State.UNSTABLE, LinkQuality.state(lat, now));
        // The connection is not answering now.
        lat.onTransactionSent(id, now);
        assertTrue(lat.stalled(now + 500_000_000L));
    }

    @Test
    void withoutEachLeavesOutOnlyThatFamily() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 20, Severity.HIGH, 1.0D, 0);
        flags(r, CheckType.KILLAURA_A, 20, Severity.HIGH, 1.0D, 20 * S);
        double[] out = new double[CheatRating.families()];
        double full = r.withoutEach(40 * S, HALF_LIFE, out);
        assertEquals(r.percent(40 * S, HALF_LIFE), Math.round(full * 100.0D));
        double noReach = out[CheatRating.family(CheckType.REACH_A)];
        double noAura = out[CheatRating.family(CheckType.KILLAURA_A)];
        assertTrue(noReach < full && noReach > 0.5D, "KillAura alone " + noReach);
        assertTrue(noAura < full && noAura > 0.5D, "Reach alone " + noAura);
        assertEquals(full, out[CheatRating.family(CheckType.TIMER_A)], 0.0D);
    }
}
