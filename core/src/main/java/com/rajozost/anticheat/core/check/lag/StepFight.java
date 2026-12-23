package com.rajozost.anticheat.core.check.lag;

/** One fight for {@link BacktrackStepChecks}: how far its blocks of answers stand above the calm level around it. */
final class StepFight {

    /** A fight's last blocks and tick runs that count. */
    static final int BLOCKS = 16;

    long end = Long.MIN_VALUE;
    final float[] lift = new float[BLOCKS];
    final float[] spread = new float[BLOCKS];
    int blocks;
    final float[] run = new float[BLOCKS];
    int runs;
    float calmLevel;
    /** Variance of a calm block's level, of its answers and of the calm ticks' arrival. */
    float calmVariance;
    float calmSpread;
    float calmRun;
    int calmRuns;
    float step;
    boolean big;
    /** How far the calm level moved over the fight, {@code NaN} until calm play after it told. */
    float moved;
    int ticks;
    int bursts;

    void start() {
        moved = Float.NaN;
        blocks = 0;
        runs = 0;
        ticks = 0;
        bursts = 0;
    }

    void addBlock(float level, float answerSpread) {
        int i = blocks++ % BLOCKS;
        lift[i] = level - calmLevel;
        spread[i] = answerSpread;
    }

    void addRun(float tickSpread) {
        run[runs++ % BLOCKS] = tickSpread;
    }

    /** The line stood {@code by} ms higher after the fight than before it: the fight is measured from the middle. */
    void calmMoved(float by) {
        moved = by;
        for (int i = 0; i < size(); i++) {
            lift[i] -= by / 2;
        }
        step -= by / 2;
    }

    /** How far its blocks stray from their mean, squared and summed. */
    double strayed() {
        int n = size();
        double mean = 0;
        for (int i = 0; i < n; i++) {
            mean += lift[i] / n;
        }
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += (lift[i] - mean) * (lift[i] - mean);
        }
        return sum;
    }

    int size() {
        return Math.min(blocks, BLOCKS);
    }

    int runSize() {
        return Math.min(runs, BLOCKS);
    }
}
