package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckSettings;

/**
 * Sensitivity presets cycled with shift-click: buffer threshold and decay per passed attack. Margin is left alone.
 * Every failed attack adds 1 to 2 to the buffer, so the threshold is roughly "failed attacks in a row until
 * confirmed".
 */
enum Preset {

    STRICT("Strict", 2.1D, 0.02D),
    DEFAULT("Default", 2.5D, 0.05D),
    RELAXED("Relaxed", 4.0D, 0.10D),
    LENIENT("Lenient", 6.0D, 0.20D);

    final String label;
    final double threshold;
    final double decay;

    Preset(String label, double threshold, double decay) {
        this.label = label;
        this.threshold = threshold;
        this.decay = decay;
    }

    CheckSettings apply(CheckSettings s) {
        return new CheckSettings(s.enabled, s.alerts, threshold, decay, s.margin);
    }

    /** The preset matching these settings, or null for hand-edited values. */
    static Preset of(CheckSettings s) {
        for (Preset p : values()) {
            if (Math.abs(p.threshold - s.threshold) < 1e-9 && Math.abs(p.decay - s.decay) < 1e-9) {
                return p;
            }
        }
        return null;
    }

    /** Next preset after the current one; hand-edited values go to {@link #DEFAULT}. */
    static Preset next(CheckSettings s) {
        Preset current = of(s);
        return current == null ? DEFAULT : values()[(current.ordinal() + 1) % values().length];
    }
}
