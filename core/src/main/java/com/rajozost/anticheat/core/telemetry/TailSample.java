package com.rajozost.anticheat.core.telemetry;

import java.util.Arrays;

/**
 * The {@link #capacity} largest values offered, ascending, and how many were offered in all: the upper tail that a
 * peaks-over-threshold fit needs (the k largest of n), in a fixed array. Not thread-safe.
 */
public final class TailSample {

    public final int capacity;
    private final double[] values;
    private int size;
    private long offered;

    public TailSample(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity " + capacity);
        }
        this.capacity = capacity;
        this.values = new double[capacity];
    }

    /** Counts {@code v} and keeps it if it is among the largest; NaN and infinities are ignored. O(capacity). */
    public void offer(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return;
        }
        offered++;
        keep(v);
    }

    private void keep(double v) {
        if (size == capacity) {
            if (v <= values[0]) {
                return;
            }
            // Drop the smallest, slide the smaller ones down until v fits.
            int i = 1;
            while (i < size && values[i] < v) {
                values[i - 1] = values[i];
                i++;
            }
            values[i - 1] = v;
            return;
        }
        int i = size;
        while (i > 0 && values[i - 1] > v) {
            values[i] = values[i - 1];
            i--;
        }
        values[i] = v;
        size++;
    }

    /** Adds another sample's tail and count (the union keeps the largest of both). */
    public void merge(TailSample other) {
        for (int i = 0; i < other.size; i++) {
            keep(other.values[i]);
        }
        offered += other.offered;
    }

    /** Restores a saved sample: {@code offered} in all, {@code kept} the largest of them (any order). */
    public void restore(long offered, double[] kept) {
        for (double v : kept) {
            if (!Double.isNaN(v) && !Double.isInfinite(v)) {
                keep(v);
            }
        }
        this.offered += Math.max(offered, kept.length);
    }

    public int size() {
        return size;
    }

    public long offered() {
        return offered;
    }

    /** NaN when empty. */
    public double max() {
        return size == 0 ? Double.NaN : values[size - 1];
    }

    /** The kept values, ascending (a copy). */
    public double[] values() {
        return Arrays.copyOf(values, size);
    }
}
