package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;

/**
 * Sensitivity presets cycled with shift-click: buffer threshold, and decay as a multiple of the check's own default
 * decay (combat checks decay per attack, timer checks per tick, so absolute values would not fit both). Margin is
 * left alone. Every failed event adds 1 to 2 to the buffer, so the threshold is roughly "failures in a row until
 * confirmed".
 */
enum Preset {

    STRICT("Strict", 2.1D, 0.4D),
    DEFAULT("Default", 2.5D, 1.0D),
    RELAXED("Relaxed", 4.0D, 2.0D),
    LENIENT("Lenient", 6.0D, 4.0D);

    final String label;
    final double threshold;
    final double decayFactor;

    Preset(String label, double threshold, double decayFactor) {
        this.label = label;
        this.threshold = threshold;
        this.decayFactor = decayFactor;
    }

    double decay(CheckType type) {
        return CheckConfig.defaultSettings(type).decay * decayFactor;
    }

    CheckSettings apply(CheckType type, CheckSettings s) {
        return new CheckSettings(s.enabled, s.alerts, threshold, decay(type), s.margin);
    }

    /** The preset matching these settings, or null for hand-edited values. */
    static Preset of(CheckType type, CheckSettings s) {
        for (Preset p : values()) {
            if (Math.abs(p.threshold - s.threshold) < 1e-9 && Math.abs(p.decay(type) - s.decay) < 1e-9) {
                return p;
            }
        }
        return null;
    }

    /** Next preset after the current one; hand-edited values go to {@link #DEFAULT}. */
    static Preset next(CheckType type, CheckSettings s) {
        Preset current = of(type, s);
        return current == null ? DEFAULT : values()[(current.ordinal() + 1) % values().length];
    }
}
