package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.util.RecentFlags;

/**
 * How many of the last knockbacks came with something a line does by itself now and then (a hold, late ticks), against
 * how often this line does it at any other time. A bad line does it at any time, a cheat when it is hit. O(1) per event,
 * O(window) per knockback that came with it, no allocation.
 */
final class KnockbackShare {

    /** Time constant of the line's own rate, in references (holds: about 25 answer pairs a second). */
    private static final double KEEP = 1.0D - 1.0D / 3000.0D;

    final SubCheck check;
    private final double priorHeld;
    private final double priorReferences;
    private final double overlap;
    private final double fullWeightMs;
    /** Decayed: the line's other moments, and those of them that had it. */
    private double references;
    private double held;
    final RecentFlags knockbacks;
    /** The lowest chance (log10) so far. */
    double lowestLog;

    /** The prior is what every line is taken to have done before it is known. */
    KnockbackShare(SubCheck check, int window, double priorHeld, double priorReferences, double fullWeightMs) {
        this(check, window, priorHeld, priorReferences, 0.0D, fullWeightMs);
    }

    /** {@code overlap}: that many references are the evidence of one (they share their ticks). 0: the rate is taken as known. */
    KnockbackShare(SubCheck check, int window, double priorHeld, double priorReferences, double overlap,
                   double fullWeightMs) {
        this.check = check;
        this.knockbacks = new RecentFlags(window);
        this.priorHeld = priorHeld;
        this.priorReferences = priorReferences;
        this.overlap = overlap;
        this.fullWeightMs = fullWeightMs;
    }

    void addReference(boolean hadIt) {
        addReference(hadIt, 1.0D);
    }

    /** One that stands for {@code weight} moments. */
    void addReference(boolean hadIt, double weight) {
        references = references * KEEP + weight;
        held = held * KEEP + (hadIt ? weight : 0.0D);
    }

    double references() {
        return references;
    }

    /** The share of the line's other moments that had it. */
    double rate() {
        return (held + priorHeld) / (references + priorReferences);
    }

    /** log10 of the chance that so many of the {@code of} last knockbacks had it at the line's own rate. */
    double log10(int of) {
        if (overlap > 0.0D) {
            return Chance.log10BetaBinomial(of, knockbacks.count(), (held + priorHeld) / overlap,
                    (references - held + priorReferences - priorHeld) / overlap);
        }
        return Chance.log10Binomial(of, knockbacks.count(), rate());
    }

    double weight(long nanos) {
        return 1.0D + Math.min(1.0D, nanos / 1e6 / fullWeightMs);
    }

    /**
     * A knockback. One that had it, for {@code nanos}, fails when so many of the last ones come by chance less often than
     * 10^-margin; {@code what} (with the ms) and {@code so} say it in the alert.
     */
    void judge(PlayerContext player, boolean hadIt, long nanos, String what, String so) {
        judge(player, hadIt, true, nanos, what, so);
    }

    /** The same, but it only fails where {@code otherwiseToo}: something else says that the knockbacks are why. */
    void judge(PlayerContext player, boolean hadIt, boolean otherwiseToo, long nanos, String what, String so) {
        knockbacks.add(hadIt);
        if (!hadIt) {
            return;
        }
        double log = log10(knockbacks.size());
        lowestLog = Math.min(lowestLog, log);
        if (log >= -check.settings().margin || !otherwiseToo) {
            check.pass();
            return;
        }
        check.failWeighted(player, weight(nanos), -log, String.format(what + "; %d of the last %d knockbacks " + so
                        + ", the connection otherwise %.2f%% (chance 10^%.1f)",
                nanos / 1e6, knockbacks.count(), knockbacks.size(), 100.0D * rate(), log));
    }
}
