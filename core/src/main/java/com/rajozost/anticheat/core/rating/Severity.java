package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;

/**
 * How far one flag went beyond its limit, in words staff can read without knowing the check's unit. Judged against
 * the magnitude at which the check itself gives a flag full weight ({@link CheckProfile#clearAt}): a flag just past
 * the limit is {@link #BORDER} (possibly measurement error), one at or beyond that magnitude is {@link #HIGH}.
 */
public enum Severity {
    BORDER("border", 0.4D),
    LOW("low", 0.75D),
    MEDIUM("medium", 0.9D),
    HIGH("high", 1.0D);

    /** Danish label. */
    public final String label;
    /** How much of the check's trust a flag this far beyond the limit keeps ({@link CheckProfile#flagTrust}). */
    public final double trust;

    Severity(String label, double trust) {
        this.label = label;
        this.trust = trust;
    }

    /** Timer speed (ticks per 50 ms) at or within this of 1.0 is {@link #BORDER}: drift and lag catch-up. */
    static final double TIMER_BORDER = 0.03D;
    static final double TIMER_LOW = 0.08D;
    static final double TIMER_HIGH = 0.25D;

    /**
     * @param magnitude the violation's magnitude (the check's own unit beyond the limit)
     * @param timerSpeed for TimerA/TimerB the estimated speed ({@link CheatRating#timerSpeed}), else ignored
     */
    public static Severity of(CheckType type, double magnitude, boolean confirmed, double timerSpeed) {
        if (type == CheckType.TIMER_A || type == CheckType.TIMER_B) {
            double off = Math.abs(timerSpeed - 1.0D);
            return off < TIMER_BORDER ? BORDER : off < TIMER_LOW ? LOW : off < TIMER_HIGH ? MEDIUM : HIGH;
        }
        double clear = CheckProfile.clearAt(type);
        if (clear <= 0.0D) {
            // A pattern or protocol check: the flag is either there or not; repetition is what the buffer measures.
            // An unproven one is never called high: nothing measured says how far it is from a legit player.
            return confirmed && CheckProfile.tier(type) != CheckProfile.Tier.TEST ? HIGH : MEDIUM;
        }
        double r = Math.max(0.0D, magnitude) / clear;
        return r < 0.1D ? BORDER : r < 0.4D ? LOW : r < 1.0D ? MEDIUM : HIGH;
    }
}
