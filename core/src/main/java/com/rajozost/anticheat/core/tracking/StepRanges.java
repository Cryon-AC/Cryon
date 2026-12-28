package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * For each number of steps a 1.7 client may have left towards a mob's last update (0-3), the lowest and highest x, y, z
 * the mob may be off the updates' path by its {@link OwnMotion}.
 */
final class StepRanges {

    private static final int STEPS = 3;
    private static final int RANGE = 6;
    private static final double[] NONE = new double[RANGE];

    private final double[] ranges = new double[(STEPS + 1) * RANGE];
    private final boolean[] possible = new boolean[STEPS + 1];

    /** On the path, with no steps left. */
    void start() {
        clear();
        possible[0] = true;
        Arrays.fill(ranges, 0, RANGE, 0.0D);
    }

    void clear() {
        Arrays.fill(possible, false);
    }

    /** An update came: every position has all its steps left. */
    void restart() {
        restartInto(this);
        possible[0] = false;
        possible[1] = false;
        possible[2] = false;
    }

    /** As {@link #restart}, but added to {@code to}. */
    void restartInto(StepRanges to) {
        for (int s = 0; s <= STEPS; s++) {
            if (possible[s]) {
                to.add(STEPS, ranges, s * RANGE, 1.0D);
            }
        }
    }

    void addAllTo(StepRanges to) {
        for (int s = 0; s <= STEPS; s++) {
            if (possible[s]) {
                to.add(s, ranges, s * RANGE, 1.0D);
            }
        }
    }

    /** Grows {@code out} to hold every range. */
    void addTo(double[] out) {
        for (int s = 0; s <= STEPS; s++) {
            for (int i = 0; i < RANGE && possible[s]; i += 2) {
                out[i] = Math.min(out[i], ranges[s * RANGE + i]);
                out[i + 1] = Math.max(out[i + 1], ranges[s * RANGE + i + 1]);
            }
        }
    }

    /** The mob may have moved by {@code low} (at most 0) to {@code high} (at least 0) more on x and z. */
    void shift(double low, double high) {
        for (int i = 0; i < ranges.length; i += 2) {
            if (i % RANGE != 2) {
                ranges[i] += low;
                ranges[i + 1] += high;
            }
        }
    }

    /**
     * A tick: one step towards the update, then the {@code motion}, down to at most {@code floor} below the path. With
     * {@code optional} the tick may not have run.
     */
    void step(double[] motion, double floor, boolean optional) {
        // Upwards, so each goes to a number of steps that has already gone on itself.
        for (int s = 0; s <= STEPS; s++) {
            if (!possible[s]) {
                continue;
            }
            int from = s * RANGE;
            double keeps = s == 0 ? 1.0D : (s - 1.0D) / s;
            int to = Math.max(0, s - 1);
            if (s == 0) {
                for (int i = 0; i < RANGE; i++) {
                    double next = ranges[i] + motion[i];
                    ranges[i] = !optional ? next : (i & 1) == 0 ? Math.min(ranges[i], next) : Math.max(ranges[i], next);
                }
            } else {
                add(to, ranges, from, keeps, motion);
                possible[s] = optional;
            }
            ranges[to * RANGE + 2] = Math.max(ranges[to * RANGE + 2], -floor);
        }
    }

    private void add(int steps, double[] from, int at, double keeps) {
        add(steps, from, at, keeps, NONE);
    }

    private void add(int steps, double[] from, int at, double keeps, double[] motion) {
        int to = steps * RANGE;
        for (int i = 0; i < RANGE; i += 2) {
            double low = from[at + i] * keeps + motion[i];
            double high = from[at + i + 1] * keeps + motion[i + 1];
            ranges[to + i] = possible[steps] ? Math.min(ranges[to + i], low) : low;
            ranges[to + i + 1] = possible[steps] ? Math.max(ranges[to + i + 1], high) : high;
        }
        possible[steps] = true;
    }
}
