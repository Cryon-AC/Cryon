package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.util.Chance;

import java.util.Arrays;

/**
 * What many fights show together: the mean of their lifts, and how sure it is that it stands above a limit. One fight says
 * little, for a line has its moods, but they do not know about the fights: over many they even out, and a delay that
 * comes with every fight does not. So the smaller a hold is, the more fights it takes, and none is too small for good.
 *
 * <p>A fight that its own packets show badly weighs less. The error is what the fights themselves stray, with what their
 * packets showed as a start ({@value #KNOWN} fights' worth). A line whose moods last as long as a fight shows them the
 * other way too: they come between the fights as often as in them, and no hold makes a fight faster than the calm play
 * around it.
 *
 * <p>The fights count from where they began to speak for a hold ({@link #startAgain}): hours without one say nothing about
 * now, only what the line does by itself. O(fights) to judge, no allocation.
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
     * At most this chance (log10) that the line's own moods made so many of the fights later. It is what holds back a line
     * with a download half of the time, which the first fights show no other way.
     */
    static final double MAX_LOG10_CHANCE = -3.4D;
    /** What {@link Moods#USUAL} weighs against the earlier fights. */
    private static final double KNOWN_MOOD = 10.0D;
    /** The last hundred fights or so count. */
    private static final double MEMORY = 0.99D;

    private final Moods moods;

    /** Of the fights since the last {@link #startAgain}. */
    private double weights;
    private double weightsSq;
    private double lifts;
    private double liftsSq;
    /** The squares of the fights that were faster than the calm play around them. */
    private double loweredSq;
    /** The weights of the fights that were later by at least {@link Moods#SLOWER}. */
    private final double[] raised = new double[Moods.SLOWER.length];
    /** Of all fights. */
    private double allWeights;
    private double allWeightsSq;
    /** The fights' own errors, squared, by their weights squared. */
    private double errors;
    /** Of the fights before the last {@link #startAgain}. They had no hold, so that is what the line does by itself. */
    private double earlierSq;
    private final double[] earlierRaised = new double[Moods.SLOWER.length];

    LiftEvidence(Moods moods) {
        this.moods = moods;
    }

    static double capped(double lift) {
        return Math.max(-MOST, Math.min(MOST, lift));
    }

    static double weight(double errorSq) {
        return 1.0D / (1.0D + errorSq / HALF_WEIGHT_SQ);
    }

    void add(double lift, double errorSq) {
        double ms = capped(lift);
        double weight = weight(errorSq);
        weights = weights * MEMORY + weight;
        weightsSq = weightsSq * MEMORY * MEMORY + weight * weight;
        lifts = lifts * MEMORY + weight * ms;
        liftsSq = liftsSq * MEMORY + weight * ms * ms;
        loweredSq = loweredSq * MEMORY + (ms < 0.0D ? weight * ms * ms : 0.0D);
        allWeights = allWeights * MEMORY + weight;
        allWeightsSq = allWeightsSq * MEMORY * MEMORY + weight * weight;
        errors = errors * MEMORY * MEMORY + weight * weight * errorSq;
        earlierSq *= MEMORY;
        for (int i = 0; i < raised.length; i++) {
            raised[i] = raised[i] * MEMORY + (ms >= Moods.SLOWER[i] ? weight : 0.0D);
            earlierRaised[i] *= MEMORY;
        }
    }

    /** True if the fights speak for a lift above {@code limit} ms, however little. */
    boolean speaksFor(double limit) {
        return lifts > limit * weights;
    }

    /** Leaves the fights so far out, but for what they say of the line. */
    void startAgain() {
        earlierSq += liftsSq;
        for (int i = 0; i < raised.length; i++) {
            earlierRaised[i] += raised[i];
        }
        empty();
    }

    /** Forgets the fights since the last {@link #startAgain}: they are reported, and say nothing of the line. */
    void clear() {
        double left = allWeights == 0.0D ? 0.0D : 1.0D - weightsSq / allWeightsSq;
        errors *= left;
        allWeightsSq -= weightsSq;
        allWeights -= weights;
        empty();
    }

    private void empty() {
        weights = 0.0D;
        weightsSq = 0.0D;
        lifts = 0.0D;
        liftsSq = 0.0D;
        loweredSq = 0.0D;
        Arrays.fill(raised, 0.0D);
    }

    /** How many fights of equal weight say as much. */
    double fights() {
        return weights == 0.0D ? 0.0D : weights * weights / weightsSq;
    }

    double mean() {
        return weights == 0.0D ? 0.0D : lifts / weights;
    }

    /**
     * What one fight is off by, squared: what its packets show, or as far up as the line's moods brought others down, or,
     * for a lift as large as its swings, as far as they move the calm play. A line that swings does not hide a small hold,
     * and nobody hides one by swinging between the fights.
     */
    private double known() {
        double fights = (earlierSq + 2.0D * loweredSq) / allWeights;
        return Math.max(errors / allWeightsSq, Math.max(fights, mean() >= Moods.SWING ? moods.swingSq() : 0.0D));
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

    /**
     * More of the fights are later by half of their mean than the line's moods make of them. How often they do is known
     * from the earlier fights and from the calm play. Every fight before is one more that these could have started from,
     * and so one more chance for the moods.
     */
    private boolean mostlyRaised(double fights) {
        int level = Moods.level(mean() / 2.0D);
        double earlier = Math.max(0.0D, allWeights - weights);
        double usual = (earlierRaised[level] + Moods.USUAL * KNOWN_MOOD) / (earlier + KNOWN_MOOD);
        double share = Math.min(0.999D, Math.max(Math.max(Moods.USUAL, usual), moods.share(level)));
        double starts = 1.0D + Math.max(0.0D, allWeights * allWeights / allWeightsSq - fights);
        int all = (int) Math.round(fights);
        int with = (int) Math.round(fights * raised[level] / weights);
        return Chance.log10Binomial(all, with, share) <= MAX_LOG10_CHANCE - Math.log10(starts);
    }

    @Override
    public String toString() {
        return String.format("%.1f±%.1f ms in %.0f", mean(), error(), fights());
    }
}
