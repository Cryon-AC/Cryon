package com.rajozost.anticheat.core.check.lag;

import java.util.Arrays;

/**
 * The line out of combat, for {@link StepFights}: the level and spread of its last blocks of answers, and how
 * far the ticks' arrivals spread.
 *
 * <p>O({@value #BLOCKS} log {@value #BLOCKS}) per fight, no allocation. Not thread safe: only the connection's network
 * thread.
 */
final class CalmLine {

    static final int BLOCKS = 32;
    static final int MIN_BLOCKS = 10;
    static final int MAX_AGE_SECONDS = 180;
    private static final int RUNS = 40;
    /** How much wider than its lower half the calm levels' spread is read at most. */
    private static final float SKEW = 1.5F;
    /** Frames about as long as a tick drift against the ticks for seconds, so the blocks of a short fight wait alike. */
    private static final int LONG_FRAME_MS = 40;
    private static final float LONG_FRAMES = 1.4F;
    /** Standard deviations of the calm blocks a line moves over a fight at most. */
    private static final int MOST_MOVED = 4;
    private static final int FLUSHED_PERCENT = 4;
    private static final long MAX_AGE_NANOS = MAX_AGE_SECONDS * 1_000_000_000L;

    private final long[] at = new long[BLOCKS];
    private final float[] level = new float[BLOCKS];
    private final float[] spread = new float[BLOCKS];
    private int next;
    private final long[] runAt = new long[RUNS];
    private final float[] run = new float[RUNS];
    private int nextRun;
    private final float[] scratch = new float[RUNS];
    /** Calm ticks and those of them that ended a burst; halved now and then, so they follow the line. */
    private int ticks;
    private int bursts;

    CalmLine() {
        Arrays.fill(at, Long.MIN_VALUE);
        Arrays.fill(runAt, Long.MIN_VALUE);
    }

    void addBlock(long sent, AnswerBlock block) {
        at[next] = sent;
        level[next] = block.level;
        spread[next] = block.spread;
        next = (next + 1) % BLOCKS;
    }

    void addRun(long nanos, float tickSpread) {
        runAt[nextRun] = nanos;
        run[nextRun] = tickSpread;
        nextRun = (nextRun + 1) % RUNS;
    }

    void addTick(boolean endsBurst) {
        ticks++;
        bursts += endsBurst ? 1 : 0;
        if (ticks >= MAX_AGE_SECONDS * 20) {
            ticks /= 2;
            bursts /= 2;
        }
    }

    /** The line itself brings the ticks in bursts. */
    boolean flushed() {
        return 100 * bursts > FLUSHED_PERCENT * ticks;
    }

    /** Reads the calm level for the fight that starts now; false when too little of the line is known. */
    boolean learn(StepFight f, long nanos) {
        int n = recent(level, at, nanos);
        if (n < MIN_BLOCKS) {
            return false;
        }
        f.calmLevel = median(scratch, n);
        // A Backtrack that holds on between two hits far apart lifts some calm blocks too, so the upper half alone
        // cannot widen the spread much.
        float sigma = Math.min((scratch[3 * n / 4] - scratch[n / 4]) / 1.35F,
                SKEW * (f.calmLevel - scratch[n / 4]) / 0.675F);
        f.calmSpread = upperQuartile(scratch, recent(spread, at, nanos));
        f.calmRuns = recent(run, runAt, nanos);
        f.calmRun = f.calmRuns == 0 ? 0 : median(scratch, f.calmRuns);
        if (12 * f.calmRun >= LONG_FRAME_MS * LONG_FRAME_MS) {
            sigma *= LONG_FRAMES;
        }
        f.calmVariance = sigma * sigma;
        return true;
    }

    /**
     * How far the level moved over the fight {@code f}: the blocks sent after {@code since} against the level before it;
     * {@code NaN} without any. A Backtrack that holds on for a while after the fight lifts the first of them, so a rise
     * is read from their lower quartile, and only as far as a line that strays like this one moves.
     */
    float moved(StepFight f, long since) {
        int n = 0;
        for (int i = 0; i < BLOCKS; i++) {
            if (at[i] != Long.MIN_VALUE && at[i] - since > 0) {
                scratch[n++] = level[i];
            }
        }
        if (n == 0) {
            return Float.NaN;
        }
        float middle = median(scratch, n) - f.calmLevel;
        float low = scratch[(n - 1) / 4] - f.calmLevel;
        float most = MOST_MOVED * (float) Math.sqrt(f.calmVariance);
        return Math.max(-most, Math.min(most, low > 0 ? low : Math.min(0, middle)));
    }

    /** Copies the values not older than {@link #MAX_AGE_SECONDS} to {@link #scratch}. */
    private int recent(float[] values, long[] times, long nanos) {
        int n = 0;
        for (int i = 0; i < values.length; i++) {
            if (times[i] != Long.MIN_VALUE && nanos - times[i] <= MAX_AGE_NANOS) {
                scratch[n++] = values[i];
            }
        }
        return n;
    }

    /** Sorts the first {@code n}. */
    static float median(float[] values, int n) {
        Arrays.sort(values, 0, n);
        return n % 2 == 1 ? values[n / 2] : (values[n / 2 - 1] + values[n / 2]) / 2;
    }

    /** Sorts the first {@code n}. At a steady frame rate only some blocks show the frames. */
    static float upperQuartile(float[] values, int n) {
        Arrays.sort(values, 0, n);
        return values[3 * n / 4];
    }
}
