package com.rajozost.anticheat.core.util;

/**
 * How often the same thing may be said: {@code burst} times at once, then once per interval; quiet time gives the burst
 * back. What is held back is counted, never lost. Any thread; no allocation.
 */
public final class RepeatLimit {

    private final long interval;
    private final long room;
    /** Per key: when its burst is whole again; 0 before the first. */
    private final long[] whole;
    private final int[] held;

    public RepeatLimit(int keys, int burst, long intervalNanos) {
        interval = intervalNanos;
        room = (burst - 1) * intervalNanos;
        whole = new long[keys];
        held = new int[keys];
    }

    /** Returns how many were held back since the last one that was let through, or -1: hold this one back too. */
    public synchronized int take(int key, long nanos) {
        long ahead = whole[key] == 0L ? 0L : Math.max(0L, whole[key] - nanos);
        if (ahead > room) {
            held[key]++;
            return -1;
        }
        long next = nanos + ahead + interval;
        whole[key] = next == 0L ? 1L : next;
        int before = held[key];
        held[key] = 0;
        return before;
    }

    /** How many are held back and not told of yet; tells of them. */
    public synchronized int takeHeld(int key) {
        int n = held[key];
        held[key] = 0;
        return n;
    }

    public int keys() {
        return held.length;
    }
}
