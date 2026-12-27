package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.util.Chance;

/**
 * What many fights show together: the mean of their lifts, and how sure it is that it stands above a limit. One fight says
 * little, for a line has its moods, but they do not know about the fights: over many they even out, and a delay that
 * comes with every fight does not. So the smaller a hold is, the more fights it takes, and none is too small for good.
 *
 * <p>A fight that its own packets show badly weighs less. The error is what the fights themselves stray, with what their
 * packets showed as a start ({@value #KNOWN} fights' worth). A line whose moods last as long as a fight shows them the
 * other way too: they come between the fights as often as in them, and no hold makes a fight faster than the calm play
 * around it. Seven sums, so a session can go on where the last one ended. O(fights) to judge, no allocation.
 */
final class LiftEvidence {

    /** Fights the errors known beforehand weigh as much as. */
    static final double KNOWN = 24.0D;
    /**
     * The fights' own spread counts up to this many times the known one: a hold that is there in some fights and not in
     * others spreads them too, and must not hide itself that way.
     */
    static final double WIDER = 4.0D;
    /** A fight known to within 5 ms weighs half: one that is known much better can still have caught the line's mood. */
    static final double HALF_WEIGHT_SQ = 25.0D;
    /** A longer hold is one of this length: a line's worst moods must not outweigh the rest (ms). */
    static final double MOST = 60.0D;
    /**
     * A lift from here on (ms) is one the fight itself has. A mood of the line brings one to this share of the fights,
     * and there must be more than chance makes of that, four of four at least: a few huge ones do not speak for the rest.
     */
    static final double RAISED_MS = 4.0D;
    static final double RAISED_BY_MOOD = 0.2D;
    static final double MAX_LOG10_CHANCE = -2.75D;
    /** The last hundred fights or so count. */
    private static final double MEMORY = 0.99D;

    private double weights;
    private double weightsSq;
    private double lifts;
    private double liftsSq;
    /** The fights' own errors, squared, by their weights squared. */
    private double errors;
    /** The weights of the fights with a lift of their own. */
    private double raised;
    /** The squares of the fights that were faster than the calm play around them. */
    private double loweredSq;

    void add(double lift, double errorSq) {
        double ms = Math.max(-MOST, Math.min(MOST, lift));
        double weight = 1.0D / (1.0D + errorSq / HALF_WEIGHT_SQ);
        weights = weights * MEMORY + weight;
        weightsSq = weightsSq * MEMORY * MEMORY + weight * weight;
        lifts = lifts * MEMORY + weight * ms;
        liftsSq = liftsSq * MEMORY + weight * ms * ms;
        errors = errors * MEMORY * MEMORY + weight * weight * errorSq;
        raised = raised * MEMORY + (ms > RAISED_MS ? weight : 0.0D);
        loweredSq = loweredSq * MEMORY + (ms < 0.0D ? weight * ms * ms : 0.0D);
    }

    void clear() {
        weights = 0.0D;
        weightsSq = 0.0D;
        lifts = 0.0D;
        liftsSq = 0.0D;
        errors = 0.0D;
        raised = 0.0D;
        loweredSq = 0.0D;
    }

    /** How many fights of equal weight say as much. */
    double fights() {
        return weights == 0.0D ? 0.0D : weights * weights / weightsSq;
    }

    double mean() {
        return weights == 0.0D ? 0.0D : lifts / weights;
    }

    /** What one fight is off by, squared: what its packets show, or as far up as the line's moods brought others down. */
    private double known() {
        return Math.max(errors / weightsSq, 2.0D * loweredSq / weights);
    }

    /** Standard error of {@link #mean}, 0 before any fight. */
    double error() {
        double fights = fights();
        if (fights == 0.0D) {
            return 0.0D;
        }
        double mean = mean();
        double known = known();
        double strayed = fights * Math.max(0.0D, liftsSq / weights - mean * mean);
        double counted = Math.min(strayed, WIDER * known * Math.max(0.0D, fights - 1.0D));
        return Math.sqrt((KNOWN * known + counted) / (KNOWN + fights - 1.0D) / fights);
    }

    /**
     * How many standard deviations of a normal distribution are as unlikely as fights without a hold giving this, if
     * their lifts were {@code limit} ms: 6 is one in a billion. 0 if too few have a lift.
     */
    double sigmasAbove(double limit) {
        double fights = fights();
        double above = mean() - limit;
        if (fights == 0.0D || above <= 0.0D || !mostlyRaised(fights)) {
            return 0.0D;
        }
        double t = above / error();
        // Student's t with this many degrees of freedom, as a normal one (Wallace 1959).
        double free = KNOWN + fights - 1.0D;
        return (8.0D * free + 1.0D) / (8.0D * free + 3.0D) * Math.sqrt(free * Math.log1p(t * t / free));
    }

    private boolean mostlyRaised(double fights) {
        int all = (int) Math.round(fights);
        int with = (int) Math.round(fights * raised / weights);
        return Chance.log10Binomial(all, with, RAISED_BY_MOOD) <= MAX_LOG10_CHANCE;
    }

    @Override
    public String toString() {
        return String.format("%.1f±%.1f ms in %.0f", mean(), error(), fights());
    }
}
