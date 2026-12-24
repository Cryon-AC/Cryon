package com.rajozost.anticheat.core.strictness;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;

/**
 * Server-wide part of adaptive strictness: the settings and, for the current {@link CheckConfig}, every check's
 * settings at each strictness step ({@link AdaptiveStrictness#STEPS} + 1 variants, shared by all players). Built
 * once per config change; thread-safe.
 *
 * <h2>A step</h2>
 * At level {@code L} (step / {@link AdaptiveStrictness#STEPS}):
 * <ul>
 *   <li>threshold: {@code 2.01 + (threshold - 2.01) x (1 - L x settings.threshold)}, never below 2.01, so one failure
 *   (weight 1-2) never confirms on its own;</li>
 *   <li>decay: {@code decay x (1 - L x settings.decay)}: a failure is remembered longer;</li>
 *   <li>margin: only for the checks in {@link #TIGHT} (margin = tolerance beyond the limit, a legit maximum measured
 *   on the corpus): {@code margin + (tight - margin) x L}. Other checks' margins mean different things (a cap, a
 *   share, a floor) and stay as configured.</li>
 * </ul>
 */
public final class StrictnessPolicy {

    /** Lowest threshold a step gives: two failures confirm, one never does. */
    static final double MIN_THRESHOLD = 2.01D;
    /**
     * Margins that tighten (index = {@link CheckType#ordinal()}, NaN = unchanged): the value at full strictness, the
     * most extreme value measured on legit traces (docs/checks): AutoClickerA 19 clicks/s
     * (autoclicker.md: legit max 18.6 over 5 s), AutoClickerD 0.81 (legit corpus at most 0.80). TimerA 15 ms (0 legit
     * failures on the corpus); the check itself never goes under the client's own frame, up to a tick (timer.md).
     */
    static final double[] TIGHT = tightMargins();

    private volatile StrictnessSettings settings;
    private volatile Variants variants;

    private static final class Variants {
        final CheckConfig base;
        final StrictnessSettings settings;
        final CheckSettings[][] table;

        Variants(CheckConfig base, StrictnessSettings settings, CheckSettings[][] table) {
            this.base = base;
            this.settings = settings;
            this.table = table;
        }
    }

    public StrictnessPolicy(StrictnessSettings settings) {
        this.settings = settings;
    }

    public StrictnessSettings settings() {
        return settings;
    }

    public void setSettings(StrictnessSettings settings) {
        this.settings = settings;
    }

    /** Every check's settings at each step for {@code base} (index [step][type ordinal]); cached per config. */
    CheckSettings[][] variants(CheckConfig base, StrictnessSettings s) {
        Variants v = variants;
        if (v != null && v.base == base && v.settings == s) {
            return v.table;
        }
        synchronized (this) {
            v = variants;
            if (v != null && v.base == base && v.settings == s) {
                return v.table;
            }
            CheckType[] types = CheckType.values();
            CheckSettings[][] table = new CheckSettings[AdaptiveStrictness.STEPS + 1][types.length];
            for (int step = 0; step <= AdaptiveStrictness.STEPS; step++) {
                double level = (double) step / AdaptiveStrictness.STEPS;
                for (CheckType t : types) {
                    table[step][t.ordinal()] = step == 0 ? base.get(t) : tighten(t, base.get(t), level, s);
                }
            }
            variants = new Variants(base, s, table);
            return table;
        }
    }

    /** One check's settings at strictness level {@code level} (0-1). */
    static CheckSettings tighten(CheckType type, CheckSettings c, double level, StrictnessSettings s) {
        double threshold = c.threshold <= MIN_THRESHOLD ? c.threshold
                : MIN_THRESHOLD + (c.threshold - MIN_THRESHOLD) * (1.0D - level * s.threshold);
        double decay = c.decay * (1.0D - level * s.decay);
        double tight = TIGHT[type.ordinal()];
        double margin = tight == tight && c.margin > tight ? c.margin + (tight - c.margin) * level : c.margin;
        if (threshold == c.threshold && decay == c.decay && margin == c.margin) {
            return c;
        }
        return new CheckSettings(c.enabled, c.alerts, threshold, decay, margin);
    }

    private static double[] tightMargins() {
        double[] t = new double[CheckType.values().length];
        java.util.Arrays.fill(t, Double.NaN);
        t[CheckType.TIMER_A.ordinal()] = 15.0D;
        t[CheckType.AUTOCLICKER_A.ordinal()] = 19.0D;
        t[CheckType.AUTOCLICKER_D.ordinal()] = 0.81D;
        return t;
    }
}
