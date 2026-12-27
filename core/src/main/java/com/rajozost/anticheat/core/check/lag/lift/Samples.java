package com.rajozost.anticheat.core.check.lag.lift;

import java.util.Arrays;

/**
 * The last values of one kind in ms, and where two bands of them stand:
 *
 * <ul>
 * <li>{@link #FAST}: the fast ones, which no lost packet and no slow frame delayed. Steady on the worst of lines.
 * <li>{@link #MIDDLE}: the middle half. Sees a hold that lets go now and then, which leaves the fast ones alone.
 * </ul>
 *
 * No allocation after start.
 */
final class Samples {

    static final int FAST = 0;
    static final int MIDDLE = 1;
    static final int BANDS = 2;
    /** The share of the values that are faster, and that are at most as slow as the band. */
    private static final double[] FROM = {0.05D, 0.25D};
    private static final double[] TO = {0.25D, 0.75D};

    private final float[] values;
    private final float[] sorted;
    private int added;

    Samples(int capacity) {
        values = new float[capacity];
        sorted = new float[capacity];
    }

    void add(float ms) {
        values[added++ % values.length] = ms;
    }

    void addAll(Samples other) {
        for (int i = 0; i < other.size(); i++) {
            add(other.values[i]);
        }
    }

    int size() {
        return Math.min(added, values.length);
    }

    void clear() {
        added = 0;
    }

    /** Reads them into {@code level}. O(n log n). */
    void measure(Level level) {
        int n = size();
        level.count = n;
        if (n == 0) {
            return;
        }
        System.arraycopy(values, 0, sorted, 0, n);
        Arrays.sort(sorted, 0, n);
        for (int band = 0; band < BANDS; band++) {
            measure(level, band, n);
        }
    }

    private void measure(Level level, int band, int n) {
        int from = (int) (FROM[band] * n);
        int to = Math.max(from + 1, (int) Math.ceil(TO[band] * n));
        // Means, not quantiles: frames as long as a tick leave only a few different values, and a quantile jumps.
        double sum = 0.0D;
        for (int i = from; i < to; i++) {
            sum += sorted[i];
        }
        int kept = to - from;
        level.ms[band] = sum / kept;
        // Its error (Tukey and McLaughlin 1963): the variance with every value cut off moved to the next one kept.
        double low = sorted[from];
        double high = sorted[to - 1];
        double mean = (sum + from * low + (n - to) * high) / n;
        double squares = from * square(low - mean) + (n - to) * square(high - mean);
        for (int i = from; i < to; i++) {
            squares += square(sorted[i] - mean);
        }
        level.errorSq[band] = squares / kept / kept;
    }

    private static double square(double d) {
        return d * d;
    }

    /** What {@link #measure} read, per band. */
    static final class Level {
        int count;
        final double[] ms = new double[BANDS];
        /** Squares of the standard errors, if the values stray one by one. */
        final double[] errorSq = new double[BANDS];
    }
}
