package com.rajozost.anticheat.core.check.lag;

/** One fight for {@link BacktrackStepChecks}: how far its blocks of answers stand above the calm level around it. */
final class StepFight {

    /** A fight's last blocks and tick runs that count. */
    static final int BLOCKS = 16;
    /** Of a fight's ticks this share (percent) ends a burst when own packets are flushed every few ticks. */
    static final int FLUSHED_PERCENT = 14;
    static final int MIN_FLUSHED = 8;
    /** A client with shorter frames answers this share (percent) of the ticks in a frame before theirs. */
    static final int EARLIER_PERCENT = 25;
    static final int MIN_ANSWERED_TICKS = 16;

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
    /** How far the keep-alives rose from calm to the fight, {@code NaN} if too few came. */
    float held;
    /** How far the calm level moved over the fight, {@code NaN} until calm play after it told. */
    float moved;
    int ticks;
    int bursts;
    /** Ticks with an answer since the one before, and those of them whose answer came in an earlier frame. */
    int answeredTicks;
    int earlierFrames;

    void start() {
        moved = Float.NaN;
        blocks = 0;
        runs = 0;
        ticks = 0;
        bursts = 0;
        answeredTicks = 0;
        earlierFrames = 0;
    }

    /** Own packets are flushed every few ticks: if the calm line does not do that, no slow frames and no slow line. */
    boolean flushed() {
        return bursts >= MIN_FLUSHED && 100 * bursts >= FLUSHED_PERCENT * ticks;
    }

    /**
     * Every answer comes with a tick: each frame lasts a whole tick, as at 20 fps under VSync, and in step with the server
     * the answers of a whole fight then wait alike for it, up to a tick. Or a client lets go of held packets in its ticks.
     */
    boolean framesLastTicks() {
        return answeredTicks >= MIN_ANSWERED_TICKS && 100 * earlierFrames < EARLIER_PERCENT * answeredTicks;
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
        lower(by / 2);
    }

    /** So much of the fight's lift is not the client's holding. */
    void lower(float ms) {
        for (int i = 0; i < size(); i++) {
            lift[i] -= ms;
        }
        step -= ms;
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

    /** Copies the first {@code size} to {@code to} from {@code at} on; returns the index after them. */
    static int copy(float[] values, int size, float[] to, int at) {
        System.arraycopy(values, 0, to, at, size);
        return at + size;
    }

    int size() {
        return Math.min(blocks, BLOCKS);
    }

    int runSize() {
        return Math.min(runs, BLOCKS);
    }
}
