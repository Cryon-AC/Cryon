package com.rajozost.anticheat.core.check.lag.lift;

/**
 * How much later one kind of packet came in a fight than in the calm play before and after it. A line that gets slower or
 * faster over minutes does so on both sides of the fight, so what is left is the fight's own. O(1) per value, a sort per
 * fight, no allocation.
 */
final class FightLift {

    /**
     * Fewest keep-alives and answers of a fight (7.5 s): longer than the stretches by which {@link Moods} knows the line. In
     * a shorter one a stream's next chunk makes all of it slower, which no stretch of the calm play ever shows.
     */
    static final int KEEP_ALIVES = 30;
    static final int ANSWERS = 150;
    /** What is left of a line's own move over the fight, squared: it need not have been in the middle all through it. */
    private static final double MOVED_LEFT = 0.25D;
    /** No line is known better than this (ms). */
    private static final double LEAST_ERROR = 0.5D;

    private final Samples calm;
    private final Samples fight;
    /** This many values in a row stray alike: they tell as much as one. */
    private final double alike;
    private final int minCalm;
    private final int minFight;

    private final Samples.Level before = new Samples.Level();
    private final Samples.Level during = new Samples.Level();
    private final Samples.Level after = new Samples.Level();

    /** The last settled fight, per band of {@link Samples}: ms above the calm play around it, its standard error squared. */
    final double[] lift = new double[Samples.BANDS];
    final double[] errorSq = new double[Samples.BANDS];

    /** {@code scratch}: as in {@link Samples}. */
    FightLift(int calmCapacity, int fightCapacity, double alike, int minCalm, int minFight, float[] scratch) {
        this.calm = new Samples(calmCapacity, scratch);
        this.fight = new Samples(fightCapacity, scratch);
        this.alike = alike;
        this.minCalm = minCalm;
        this.minFight = minFight;
    }

    void addCalm(float ms) {
        calm.add(ms);
    }

    void addFight(float ms) {
        fight.add(ms);
    }

    int calmSize() {
        return calm.size();
    }

    boolean knowsCalm() {
        return calm.size() >= minCalm;
    }

    /** The fight was too short to say anything: the next one goes on with it. */
    boolean tooShort() {
        return before.count >= minCalm && fight.size() > 0 && fight.size() < minFight;
    }

    /** A fight starts: the calm play since the last one is what came before it. Returns where that stood. */
    Samples.Level start() {
        calm.measure(before);
        calm.clear();
        fight.clear();
        return before;
    }

    /** The fight so far is reported: only the rest of it counts. */
    void dropFight() {
        fight.clear();
    }

    /** The clock the values are read on jumped: nothing before counts any more. */
    void forget() {
        calm.clear();
        fight.clear();
        before.count = 0;
    }

    /** The fight is over and the calm play after it known: true if {@link #lift} now is this fight's. */
    boolean settle() {
        if (before.count < minCalm || calm.size() < minCalm || fight.size() < minFight) {
            return false;
        }
        fight.measure(during);
        calm.measure(after);
        for (int band = 0; band < Samples.BANDS; band++) {
            lift[band] = during.ms[band] - (before.ms[band] + after.ms[band]) / 2.0D;
            double moved = after.ms[band] - before.ms[band];
            errorSq[band] = LEAST_ERROR * LEAST_ERROR + MOVED_LEFT * moved * moved
                    + alike * (during.errorSq[band] + (before.errorSq[band] + after.errorSq[band]) / 4.0D);
        }
        return true;
    }
}
