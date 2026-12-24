package com.rajozost.anticheat.core.util;

/** The lowest value over the last span of time ({@code System.nanoTime()}): O(1) amortised, no allocation. */
public final class MinWindow {

    /** More values that could still become the lowest than this: the oldest one is forgotten. */
    private static final int SIZE = 256;

    private final long[] at = new long[SIZE];
    private final long[] values = new long[SIZE];
    private long span;
    /** The first and the end of what is kept, oldest first and with rising values. */
    private int head;
    private int end;

    public MinWindow(long span) {
        this.span = span;
    }

    public void add(long nanos, long value) {
        while (end != head && values[end - 1 & SIZE - 1] >= value) {
            end--;
        }
        if (end - head == SIZE) {
            head++;
        }
        at[end & SIZE - 1] = nanos;
        values[end++ & SIZE - 1] = value;
    }

    /** The latest value held until now: it counts for as long again. */
    public void hold(long nanos) {
        at[end - 1 & SIZE - 1] = nanos;
    }

    /** Adds {@code delta} to every value. */
    public void shift(long delta) {
        for (int i = head; i != end; i++) {
            values[i & SIZE - 1] += delta;
        }
    }

    /** The lowest value; the latest one counts however old it is. 0 if there is none. */
    public long min(long nanos) {
        while (end - head > 1 && nanos - at[head & SIZE - 1] > span) {
            head++;
        }
        return end == head ? 0L : values[head & SIZE - 1];
    }

    public void restart(long span) {
        this.span = span;
        end = head;
    }
}
