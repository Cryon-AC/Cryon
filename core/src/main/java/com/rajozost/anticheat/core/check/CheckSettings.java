package com.rajozost.anticheat.core.check;

/**
 * Immutable settings of one check.
 *
 * <h2>Buffer</h2>
 * Every failed attack adds {@code 1 + min(1, magnitude / fullWeightAt)} to the check's buffer (so between 1 and 2,
 * and a single attack can never reach a threshold above 2); every passed attack removes {@code decay}. Decay is per
 * attack, not per time, so an idle player does not recover. A violation is raised each time a failed attack leaves
 * the buffer at or above {@code threshold}; every failed attack is still reported, marked confirmed or not. The buffer
 * is capped at {@code 2 * threshold}.
 */
public final class CheckSettings {

    /**
     * Measured on the first real corpus (2026-10-20: 1,170 legit hits with zero failed attacks for every check). See
     * {@code docs/checks/}.
     */
    public static final CheckSettings DEFAULT = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    public final boolean enabled;
    public final boolean alerts;
    /** Buffer level at which failed attacks count as confirmed violations. */
    public final double threshold;
    /** Buffer removed per passed attack. */
    public final double decay;
    /** Amount beyond the vanilla limit (blocks) that is still treated as a pass. 0 = the model's own slack only. */
    public final double margin;

    public CheckSettings(boolean enabled, boolean alerts, double threshold, double decay, double margin) {
        // Written so NaN fails too: a NaN decay would make the buffer NaN at the first pass (never confirmed again).
        if (!(threshold > 2.0D) || !(decay >= 0.0D) || !(margin >= 0.0D)) {
            throw new IllegalArgumentException("threshold must be > 2, decay and margin >= 0");
        }
        this.enabled = enabled;
        this.alerts = alerts;
        this.threshold = threshold;
        this.decay = decay;
        this.margin = margin;
    }

    public CheckSettings withEnabled(boolean value) {
        return new CheckSettings(value, alerts, threshold, decay, margin);
    }

    public CheckSettings withAlerts(boolean value) {
        return new CheckSettings(enabled, value, threshold, decay, margin);
    }

    @Override
    public String toString() {
        return "enabled=" + enabled + " alerts=" + alerts + " threshold=" + threshold + " decay=" + decay
                + " margin=" + margin;
    }
}
