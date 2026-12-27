package com.rajozost.anticheat.core.latency;

import java.util.Arrays;

/**
 * The last {@value #SIZE} transaction round trips, also kept in ascending order: every check asks for the median with each
 * judgement. O({@value #SIZE}) shift per answer, no allocation. Written by the network thread, which alone may read
 * {@link #fastest}; synchronized for the rare reader of the median on another thread (diagnostics).
 */
final class RecentRtts {

    static final int SIZE = 64;

    private final long[] window = new long[SIZE];
    private final long[] sorted = new long[SIZE];
    private int count;
    private int next;

    synchronized void add(long rtt) {
        int n = count;
        if (n == SIZE) {
            // Drop the evicted value: any slot holding it will do, equal values are interchangeable.
            int at = Arrays.binarySearch(sorted, 0, n, window[next]);
            n--;
            System.arraycopy(sorted, at + 1, sorted, at, n - at);
        }
        int at = Arrays.binarySearch(sorted, 0, n, rtt);
        if (at < 0) {
            at = -at - 1;
        }
        System.arraycopy(sorted, at, sorted, at + 1, n - at);
        sorted[at] = rtt;
        window[next] = rtt;
        next = (next + 1) % SIZE;
        count = n + 1;
    }

    /** -1 without samples. */
    synchronized long median() {
        return count == 0 ? -1L : sorted[count / 2];
    }

    /** -1 without samples. */
    long fastest() {
        return count == 0 ? -1L : sorted[0];
    }
}
