package com.rajozost.anticheat.core.check.killaura;

/**
 * 1.13+: the mouse step as an interval that every turn so far narrows, if each of them was made at once. These releases
 * keep the sensitivity as any double ({@code Protocols.sliderSensitivity}), so the exact step cannot be looked up as
 * {@link MouseFloat} does; but a turn of {@code k} whole steps added once and rounded to float once leaves only the
 * steps {@code (to - from ± half an ulp) / k}. Turn after turn made at once keeps one step possible for all of them (the
 * step in double or rounded to float, added in either). A mouse rounds after every cursor event or frame and misses the
 * float of the whole turn by an ulp or more again and again, which leaves no step.
 */
final class OneTurnFit {

    /** The turn fits the step of the turns before it. */
    static final int FITS = 1;
    /** No step makes this turn and the ones before it at once. */
    static final int MISSES = -1;
    /** Too few turns left a step to tell by. */
    static final int UNKNOWN = 0;

    /** Turns that must leave a step before one can miss it. */
    static final int LEARN_TURNS = 4;
    /** Misses in a row before the step is learnt again: one turn of the hand does not replace it. */
    static final int FORGET_MISSES = 3;
    /** Rounding of the product of count and step in float, twice (relative). */
    private static final double PRODUCT_ROUNDING = 1.2e-7D;

    private double lo;
    private double hi;
    /** Turns that left the step, up to {@link #LEARN_TURNS}; 0 while there is none. */
    private int learnt;
    private int misses;

    void reset() {
        learnt = 0;
    }

    /**
     * Whether one rounding of {@code k} whole steps turned {@code from} into {@code to} with a step the turns before
     * leave: {@link #FITS}, {@link #MISSES} or {@link #UNKNOWN}. {@code step} is the mouse's step, known to {@code
     * error}.
     */
    int turn(float from, float to, int k, double step, double error) {
        double slop = PRODUCT_ROUNDING * Math.abs((double) to - (double) from);
        double a = (((double) to + (double) Math.nextAfter(to, Double.NEGATIVE_INFINITY)) / 2.0D - slop - from) / k;
        double b = (((double) to + (double) Math.nextAfter(to, Double.POSITIVE_INFINITY)) / 2.0D + slop - from) / k;
        double least = Math.min(a, b);
        double most = Math.max(a, b);
        if (learnt > 0 && Math.max(lo, least) <= Math.min(hi, most)) {
            lo = Math.max(lo, least);
            hi = Math.min(hi, most);
            misses = 0;
            if (learnt == LEARN_TURNS) {
                return FITS;
            }
            learnt++;
            return UNKNOWN;
        }
        boolean known = learnt == LEARN_TURNS;
        if (known && ++misses < FORGET_MISSES) {
            return MISSES;
        }
        lo = Math.max(step - error, least);
        hi = Math.min(step + error, most);
        learnt = lo <= hi ? 1 : 0;
        misses = 0;
        return known ? MISSES : UNKNOWN;
    }
}
