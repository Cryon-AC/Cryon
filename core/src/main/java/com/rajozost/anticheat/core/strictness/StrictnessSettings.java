package com.rajozost.anticheat.core.strictness;

/**
 * Immutable settings of adaptive strictness ({@code adaptive:} in {@code config.yml}). See
 * {@code docs/checks/adaptive.md}.
 */
public final class StrictnessSettings {

    /** Built-in values. */
    public static final StrictnessSettings DEFAULTS = new StrictnessSettings(true, 0.25D, 0.80D, 0.15D, 20, 1.0D,
            0.5D, 0.6D, 7.0D, 0.6D);
    /** Off: every player has the configured settings. */
    public static final StrictnessSettings OFF = new StrictnessSettings(false, 0.25D, 0.80D, 0.15D, 20, 1.0D, 0.5D,
            0.6D, 7.0D, 0.6D);

    public final boolean enabled;
    /** Suspicion (0-1, the cheat rating without the check's own family) at which tightening starts. */
    public final double start;
    /** Suspicion at which a check is at its strictest. */
    public final double full;
    /** Added to {@link #start} for a player with a long clean history. */
    public final double cleanBonus;
    /** Stored sessions without a confirmed flag in the history that make a history clean. */
    public final int cleanSessions;
    /** Share of the way from the threshold down to 2.01 (two failures) at full strictness. */
    public final double threshold;
    /** Share of the decay removed at full strictness (a failure is remembered longer). */
    public final double decay;
    /** Highest suspicion the stored history alone gives (a high earlier rating). */
    public final double historyCap;
    /** Days after which the stored peak rating counts half. */
    public final double historyHalfLifeDays;
    /** Suspicion a ShiftA failure gives, halved every rating half-life. */
    public final double shiftBoost;

    public StrictnessSettings(boolean enabled, double start, double full, double cleanBonus, int cleanSessions,
                              double threshold, double decay, double historyCap, double historyHalfLifeDays,
                              double shiftBoost) {
        // Written so NaN fails too: a NaN share would make every tightened check's settings NaN.
        if (!(start >= 0.0D && full > start && full <= 1.0D) || !(cleanBonus >= 0.0D) || cleanSessions < 0
                || !share(threshold) || !share(decay) || !share(historyCap) || !(historyHalfLifeDays > 0.0D)
                || !share(shiftBoost)) {
            throw new IllegalArgumentException("adaptive: need 0 <= start < full <= 1, shares 0-1, half-life > 0");
        }
        this.enabled = enabled;
        this.start = start;
        this.full = full;
        this.cleanBonus = cleanBonus;
        this.cleanSessions = cleanSessions;
        this.threshold = threshold;
        this.decay = decay;
        this.historyCap = historyCap;
        this.historyHalfLifeDays = historyHalfLifeDays;
        this.shiftBoost = shiftBoost;
    }

    private static boolean share(double v) {
        return v >= 0.0D && v <= 1.0D;
    }

    @Override
    public String toString() {
        return "enabled=" + enabled + " start=" + start + " full=" + full + " clean-bonus=" + cleanBonus
                + " clean-sessions=" + cleanSessions + " threshold=" + threshold + " decay=" + decay
                + " history-cap=" + historyCap + " history-half-life-days=" + historyHalfLifeDays
                + " shift-boost=" + shiftBoost;
    }
}
