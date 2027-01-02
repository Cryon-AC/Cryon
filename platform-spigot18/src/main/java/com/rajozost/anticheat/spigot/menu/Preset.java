package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;

/**
 * Sensitivity presets cycled with shift-click, each measured from the rule's own default: {@link #DEFAULT} is exactly
 * the release's threshold and decay, the milder ones multiply both. {@link #STRICT} lowers the standard threshold
 * alone, as {@link ClaudeConfig} does: a rule that has another one has it for a reason. Margin is left alone.
 */
enum Preset {

    STRICT("Strict", 1.0D, ClaudeConfig.DECAY_FACTOR),
    DEFAULT("Normal", 1.0D, 1.0D),
    RELAXED("Mild", 1.6D, 2.0D),
    LENIENT("Lenient", 2.4D, 4.0D);

    final String label;
    final double thresholdFactor;
    final double decayFactor;

    Preset(String label, double thresholdFactor, double decayFactor) {
        this.label = label;
        this.thresholdFactor = thresholdFactor;
        this.decayFactor = decayFactor;
    }

    double threshold(CheckType type) {
        double own = CheckConfig.defaultSettings(type).threshold;
        return this == STRICT && own == CheckSettings.DEFAULT.threshold ? ClaudeConfig.THRESHOLD
                : own * thresholdFactor;
    }

    double decay(CheckType type) {
        return CheckConfig.defaultSettings(type).decay * decayFactor;
    }

    CheckSettings apply(CheckType type, CheckSettings s) {
        return new CheckSettings(s.enabled, s.alerts, threshold(type), decay(type), s.margin);
    }

    /** The preset matching these settings, or null for hand-edited values. */
    static Preset of(CheckType type, CheckSettings s) {
        // A rule without decay and with a threshold of its own is as strict as it gets: Strict is its default.
        if (DEFAULT.matches(type, s)) {
            return DEFAULT;
        }
        for (Preset p : values()) {
            if (p.matches(type, s)) {
                return p;
            }
        }
        return null;
    }

    private boolean matches(CheckType type, CheckSettings s) {
        return Math.abs(threshold(type) - s.threshold) < 1e-9 && Math.abs(decay(type) - s.decay) < 1e-9;
    }

    /** Next preset after the current one; hand-edited values go to {@link #DEFAULT}. */
    static Preset next(CheckType type, CheckSettings s) {
        Preset current = of(type, s);
        return current == null ? DEFAULT : values()[(current.ordinal() + 1) % values().length];
    }
}
