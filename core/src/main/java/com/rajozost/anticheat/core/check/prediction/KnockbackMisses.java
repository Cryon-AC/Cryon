package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * PredictionA's misses in the tick that takes a knockback and those that cut or refuse one, which come once per
 * knockback and not every tick: only the knockbacks taken whole count as passes, so what the ticks between two of
 * them take off does not hide a cheat that changes some of them.
 *
 * <p>A miss that one share of the knockback explains to the tolerance ({@code KnockbackShare}) is worth half the
 * threshold, and the knockbacks taken whole leave that half for the next {@link #MEMORY} of them: the second knockback
 * cut like that confirms, however rarely the client does it. Main thread, one per connection.
 */
final class KnockbackMisses {

    /** What a knockback taken whole takes off, in passed ticks. */
    static final int TAKEN_PASSES = 5;
    /**
     * A cut counts towards the next one for this many knockbacks taken whole (about a quarter of an hour of fights):
     * two single ones hours apart are no pattern, and a client that cuts fewer than that has nothing from it.
     */
    static final int MEMORY = 1_000;
    /** A share of a knockback this close to all of it, in blocks off, can be rounding: a miss like any other. */
    static final double CUT_FROM = 1.0E-4D;

    final SubCheck rule = new SubCheck(CheckType.PREDICTION_A);
    private long taken;
    /** {@link #taken} at the last cut, and which knockback it was. */
    private long cutAt = -MEMORY;
    private long cutKnockback = Long.MIN_VALUE;

    /** The client took a knockback whole, in a judged tick. */
    void taken(CheckSettings s) {
        taken++;
        double kept = taken - cutAt <= MEMORY ? s.threshold / 2.0D : 0.0D;
        if (kept == 0.0D || rule.buffer() - s.decay * TAKEN_PASSES >= kept) {
            rule.pass(s, TAKEN_PASSES);
        }
    }

    /**
     * A miss of {@code excess} blocks; returns what it weighs. {@code share}: a share of the knockback explains it;
     * {@code knockback}: which one, so that a cut spread over several ticks is one.
     */
    double miss(CheckSettings s, double weight, double excess, boolean share, long knockback) {
        double w = weight;
        if (share && excess >= CUT_FROM && knockback != cutKnockback) {
            cutAt = taken;
            cutKnockback = knockback;
            w = Math.max(weight, s.threshold / 2.0D);
        }
        rule.failQuietly(s, w);
        return w;
    }

    /** Knockbacks the client surely took whole, in a judged tick. */
    long taken() {
        return taken;
    }
}
