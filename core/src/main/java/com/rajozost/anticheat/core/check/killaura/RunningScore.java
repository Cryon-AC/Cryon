package com.rajozost.anticheat.core.check.killaura;

/**
 * The scores of the last {@value #KEPT} windows, each about normal, and the most the newest 1 to {@value #KEPT} of them
 * say together: their sum over the square root of their number. A strong cheat shows in one window, a weak one adds up.
 */
final class RunningScore {

    static final int KEPT = 12;

    private final double[] scores = new double[KEPT];
    private int count;
    private int next;
    private double best = Double.NEGATIVE_INFINITY;
    private int windows;

    void add(double score) {
        scores[next] = score;
        next = (next + 1) % KEPT;
        count = Math.min(KEPT, count + 1);
        best = Double.NEGATIVE_INFINITY;
        double sum = 0.0D;
        for (int n = 1; n <= count; n++) {
            sum += scores[(next - n + KEPT) % KEPT];
            if (sum / Math.sqrt(n) > best) {
                best = sum / Math.sqrt(n);
                windows = n;
            }
        }
    }

    double best() {
        return best;
    }

    /** How many windows {@link #best} is the sum of. */
    int windows() {
        return windows;
    }

    void clear() {
        count = 0;
    }
}
