package com.rajozost.anticheat.core.strictness;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.rating.CheatRating;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdaptiveStrictnessTest {

    private static final long S = 1_000_000_000L;
    private static final long HALF_LIFE = 300 * S;
    private final CheckConfig base = CheckConfig.defaults();

    private AdaptiveStrictness strictness(StrictnessSettings s) {
        return new AdaptiveStrictness(() -> base, new StrictnessPolicy(s));
    }

    private static void flags(CheatRating r, CheckType type, int n) {
        for (int i = 0; i < n; i++) {
            r.record(type, true, 0.95D, i * S, HALF_LIFE);
        }
    }

    @Test
    void cleanPlayerHasTheConfiguredSettings() {
        AdaptiveStrictness a = strictness(StrictnessSettings.DEFAULTS);
        a.update(new CheatRating(), 0L, HALF_LIFE);
        for (CheckType t : CheckType.values()) {
            assertSame(base.get(t), a.get(t), t.id());
        }
        assertEquals(0, a.maxStep());
    }

    @Test
    void otherFamiliesTightenACheckButItsOwnFlagsDoNot() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 40);
        AdaptiveStrictness a = strictness(StrictnessSettings.DEFAULTS);
        a.update(r, 40 * S, HALF_LIFE);
        // Reach 75 %: every other family at step 3 of 4 ((0.75 - 0.25) / 0.55 = 0.91), Reach itself untouched.
        assertSame(base.get(CheckType.REACH_A), a.get(CheckType.REACH_A));
        assertEquals(3, a.step(CheckType.TIMER_A));
        CheckSettings timer = a.get(CheckType.TIMER_A);
        CheckSettings configured = base.get(CheckType.TIMER_A);
        assertTrue(timer.threshold < configured.threshold && timer.threshold >= StrictnessPolicy.MIN_THRESHOLD);
        assertTrue(timer.decay < configured.decay);
        assertEquals(50.0D + (15.0D - 50.0D) * 0.75D, timer.margin, 1e-9);
        // A margin with another meaning (KillAura's) is not touched.
        assertEquals(base.get(CheckType.KILLAURA_D).margin, a.get(CheckType.KILLAURA_D).margin, 0.0D);
        // The config is cached until a step changes.
        assertSame(a.config(), a.config());
    }

    @Test
    void fullStrictnessNeedsTwoFailuresNeverOne() {
        CheckSettings c = new CheckSettings(true, true, 6.0D, 0.2D, 0.0D);
        CheckSettings t = StrictnessPolicy.tighten(CheckType.SPEED_A, c, 1.0D, StrictnessSettings.DEFAULTS);
        assertEquals(StrictnessPolicy.MIN_THRESHOLD, t.threshold, 1e-9);
        assertEquals(0.1D, t.decay, 1e-9);
        assertTrue(t.threshold > 2.0D, "one failure weighs at most 2");
    }

    @Test
    void historyAndShiftRaiseEveryFamily() {
        AdaptiveStrictness a = strictness(StrictnessSettings.DEFAULTS);
        a.setHistory(90, 0.0D, false);
        a.update(new CheatRating(), 0L, HALF_LIFE);
        // History capped at 0.6: (0.6 - 0.25) / 0.55 = 0.64 -> step 2.
        assertEquals(2, a.step(CheckType.REACH_A));
        AdaptiveStrictness b = strictness(StrictnessSettings.DEFAULTS);
        b.shift(0L);
        b.update(new CheatRating(), 0L, HALF_LIFE);
        assertEquals(2, b.step(CheckType.AUTOCLICKER_A));
        b.update(new CheatRating(), 4 * HALF_LIFE, HALF_LIFE);
        assertEquals(0, b.step(CheckType.AUTOCLICKER_A), "a ShiftA boost fades like the rating");
    }

    @Test
    void longCleanHistoryStartsLater() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 2);
        double without = r.withoutEach(2 * S, HALF_LIFE, new double[CheatRating.families()]);
        assertTrue(without > 0.25D && without < 0.40D, "rating " + without);
        AdaptiveStrictness fresh = strictness(StrictnessSettings.DEFAULTS);
        fresh.update(r, 2 * S, HALF_LIFE);
        AdaptiveStrictness clean = strictness(StrictnessSettings.DEFAULTS);
        clean.setHistory(0, 0.0D, true);
        clean.update(r, 2 * S, HALF_LIFE);
        assertTrue(fresh.step(CheckType.TIMER_A) >= 0);
        assertEquals(0, clean.step(CheckType.TIMER_A));
    }

    @Test
    void offMeansTheServerConfig() {
        CheatRating r = new CheatRating();
        flags(r, CheckType.REACH_A, 40);
        AdaptiveStrictness a = strictness(StrictnessSettings.OFF);
        a.update(r, 40 * S, HALF_LIFE);
        assertSame(base, a.config());
    }

    @org.junit.jupiter.api.Test
    void notANumberIsRefused() {
        double nan = Double.NaN;
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new StrictnessSettings(true, 0.25D, 0.8D, 0.15D, 20, nan, 0.5D, 0.5D, 7D, 0.5D));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new StrictnessSettings(true, 0.25D, 0.8D, 0.15D, 20, 1D, nan, 0.5D, 7D, 0.5D));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new StrictnessSettings(true, 0.25D, 0.8D, nan, 20, 1D, 0.5D, 0.5D, 7D, 0.5D));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new StrictnessSettings(true, 0.25D, 0.8D, 0.15D, 20, 1D, 0.5D, nan, 7D, 0.5D));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new StrictnessSettings(true, 0.25D, 0.8D, 0.15D, 20, 1D, 0.5D, 0.5D, 7D, nan));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> new StrictnessSettings(true, 0.25D, 0.8D, 0.15D, 20, 1D, 1D, 1D, 7D, 1D));
    }
}
