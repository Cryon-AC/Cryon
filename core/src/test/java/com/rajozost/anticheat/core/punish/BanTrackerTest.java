package com.rajozost.anticheat.core.punish;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BanTrackerTest {

    private static final long SEC = TimeUnit.SECONDS.toNanos(1);
    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);
    private static final long MIN = TimeUnit.MINUTES.toNanos(1);

    @Test
    void simpleBansAtTheTenthConfirmedReach() {
        BanRules rules = BanRules.DEFAULT.withBanVl(CheckType.REACH_A, 10);
        BanTracker t = new BanTracker();
        for (int i = 1; i < 10; i++) {
            assertNull(t.record(CheckType.REACH_A, true, i * SEC, rules));
            // Unconfirmed flags do not count unless count-flags is on.
            assertNull(t.record(CheckType.REACH_A, false, i * SEC, rules));
        }
        BanTracker.Verdict v = t.record(CheckType.REACH_A, true, 10 * SEC, rules);
        assertNotNull(v);
        assertEquals(CheckType.REACH_A, v.trigger);
        assertEquals(10, v.vl);
        assertEquals(0, t.count(CheckType.REACH_A), "reset after a ban");
        assertEquals(1, t.bans());
    }

    @Test
    void simpleCanCountEveryFlag() {
        BanRules rules = BanRules.DEFAULT.withCountFlags(true).withBanVl(CheckType.REACH_A, 10);
        BanTracker t = new BanTracker();
        for (int i = 1; i < 10; i++) {
            assertNull(t.record(CheckType.REACH_A, false, i * SEC, rules));
        }
        assertNotNull(t.record(CheckType.REACH_A, false, 10 * SEC, rules));
    }

    @Test
    void zeroBanVlNeverBans() {
        BanRules rules = BanRules.DEFAULT;
        BanTracker t = new BanTracker();
        for (int i = 1; i < 1000; i++) {
            assertNull(t.record(CheckType.KNOCKBACK_DISPLACE_B, true, i * SEC, rules));
        }
    }

    @Test
    void countersAreForgottenAfterTheMemory() {
        BanRules rules = BanRules.DEFAULT.withBanVl(CheckType.REACH_A, 3);
        BanTracker t = new BanTracker();
        t.record(CheckType.REACH_A, true, SEC, rules);
        t.record(CheckType.REACH_A, true, 2 * SEC, rules);
        long later = 2 * SEC + (BanRules.DEFAULT_MEMORY_MINUTES + 1) * MIN;
        assertNull(t.record(CheckType.REACH_A, true, later, rules));
        assertEquals(1, t.count(CheckType.REACH_A));
    }

    @Test
    void advancedBansOnFourExactViolationsInABurst() {
        BanRules rules = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED);
        BanTracker t = new BanTracker();
        for (int i = 1; i <= 3; i++) {
            assertNull(t.record(CheckType.REACH_A, true, i * SEC, rules));
        }
        BanTracker.Verdict v = t.record(CheckType.REACH_A, true, 4 * SEC, rules);
        assertNotNull(v);
        assertTrue(v.summary.startsWith("score "), v.summary);
        assertTrue(v.summary.contains("Reach (A)"), v.summary);
    }

    @Test
    void advancedScoreDecaysSoSlowViolationsNeverBan() {
        BanRules rules = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED);
        BanTracker t = new BanTracker();
        // One exact violation every 10 minutes (one half-life): the score settles at 2 * 25 = 50.
        for (int i = 1; i <= 50; i++) {
            assertNull(t.record(CheckType.REACH_A, true, i * 10 * MIN / 2, rules), "violation " + i);
        }
        assertTrue(t.score(250 * MIN, rules) < rules.banScore);
    }

    @Test
    void advancedCombinesFamilies() {
        BanRules rules = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED);
        // Statistical checks are worth 15: alone, six are 90 (no ban) ...
        BanTracker alone = new BanTracker();
        for (int i = 1; i <= 6; i++) {
            assertNull(alone.record(CheckType.KNOCKBACK_DELAY_B, true, i * SEC, rules));
        }
        // ... but from three families the bonus brings five over 100.
        BanTracker mixed = new BanTracker();
        // 15 + 18.75 + 22.5 + 22.5 + 22.5 = 101.25
        CheckType[] mix = {CheckType.KNOCKBACK_DELAY_B, CheckType.TIMER_B, CheckType.AUTOCLICKER_B,
                CheckType.KNOCKBACK_DELAY_B};
        for (int i = 0; i < mix.length; i++) {
            assertNull(mixed.record(mix[i], true, (i + 1) * MS, rules), "flag " + i);
        }
        BanTracker.Verdict v = mixed.record(CheckType.TIMER_B, true, 5 * MS, rules);
        assertNotNull(v);
        assertTrue(v.summary.contains("Velocity (KnockbackDelayB)") && v.summary.contains("Timer (B)"), v.summary);
    }

    @Test
    void checksOfTheTargetsPositionGiveEachOtherNoComboBonus() {
        BanRules rules = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED);
        BanTracker t = new BanTracker();
        t.record(CheckType.REACH_A, true, MS, rules);
        t.record(CheckType.HITBOX_A, true, 2 * MS, rules);
        assertEquals(50.0D, t.score(2 * MS, rules), 0.01D);
        t.record(CheckType.TIMER_A, true, 3 * MS, rules);
        assertEquals(81.25D, t.score(3 * MS, rules), 0.01D, "one other family: 25 * 1.25");
    }

    @Test
    void advancedUnconfirmedFlagsCountOnlyTheirFactor() {
        BanRules none = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED);
        BanTracker t = new BanTracker();
        for (int i = 1; i <= 100; i++) {
            assertNull(t.record(CheckType.REACH_A, false, i * SEC, none));
        }
        BanRules claude = ClaudeConfig.banRules();
        BanTracker c = new BanTracker();
        int flags = 0;
        while (c.record(CheckType.REACH_A, false, (++flags) * MS, claude) == null) {
            assertTrue(flags < 100);
        }
        assertEquals(40, flags, "100 / (25 * 0.1)");
    }

    @Test
    void escalationStepsAndFallback() {
        long[] steps = ClaudeConfig.ESCALATION;
        assertEquals(60L, Escalation.minutes(steps, 0, 15L));
        assertEquals(1440L, Escalation.minutes(steps, 1, 15L));
        assertEquals(10080L, Escalation.minutes(steps, 2, 15L));
        assertEquals(0L, Escalation.minutes(steps, 3, 15L));
        assertEquals(0L, Escalation.minutes(steps, 9, 15L));
        assertEquals(15L, Escalation.minutes(new long[0], 4, 15L));
    }

    @Test
    void parsesModes() {
        assertEquals(BanRules.Mode.ADVANCED, BanRules.Mode.parse(" Advanced "));
        assertEquals(BanRules.Mode.SIMPLE, BanRules.Mode.parse("simple"));
        assertNull(BanRules.Mode.parse("x"));
    }
}
