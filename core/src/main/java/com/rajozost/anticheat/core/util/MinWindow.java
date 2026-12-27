package com.rajozost.anticheat.core.util;

/**
 * The lowest value over the last span of time ({@code System.nanoTime()}). O(1) amortised; its arrays double when a span
 * needs more, up to {@value #MOST} values, and then never again: most spans need a few.
 */
public final class MinWindow {

    /** More values that could still become the lowest than this: the oldest one is forgotten. */
    private static final int MOST = 256;

    /** As long as each other, a power of two. */
    private long[] at = new long[MOST / 8];
    private long[] values = new long[MOST / 8];
    private long span;
    /** The first and the end of what is kept, oldest first and with rising values. */
    private int head;
    private int end;

    public MinWindow(long span) {
        this.span = span;
    }

    public void add(long nanos, long value) {
        while (end != head && values[end - 1 & at.length - 1] >= value) {
            end--;
        }
        if (end - head == MOST) {
            head++;
        } else if (end - head == at.length) {
            grow();
        }
        at[end & at.length - 1] = nanos;
        values[end++ & at.length - 1] = value;
    }

    private void grow() {
        int size = 2 * at.length;
        long[] when = new long[size];
        long[] what = new long[size];
        for (int i = head; i != end; i++) {
            when[i & size - 1] = at[i & at.length - 1];
            what[i & size - 1] = values[i & at.length - 1];
        }
        at = when;
        values = what;
    }

    /** The latest value held until now: it counts for as long again. */
    public void hold(long nanos) {
        at[end - 1 & at.length - 1] = nanos;
    }

    /** Adds {@code delta} to every value. */
    public void shift(long delta) {
        for (int i = head; i != end; i++) {
            values[i & at.length - 1] += delta;
        }
    }

    /** The lowest value; the latest one counts however old it is. 0 if there is none. */
    public long min(long nanos) {
        while (end - head > 1 && nanos - at[head & at.length - 1] > span) {
            head++;
        }
        return end == head ? 0L : values[head & at.length - 1];
    }

    public void restart(long span) {
        this.span = span;
        end = head;
    }
}
