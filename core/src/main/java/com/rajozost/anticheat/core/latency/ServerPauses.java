package com.rajozost.anticheat.core.latency;

/**
 * When the server itself stood still. It writes one own transaction every tick (main thread), and the send time is taken
 * on the connection's network thread as it encodes it. A gap of {@value #MIN_MS} ms or more between two of them means the
 * tick loop, the network thread, the whole JVM (GC) or the machine (swap, CPU steal) stood still, and everything the
 * client sent meanwhile is read late, all at once. The gap minus one tick is a pause. No allocation.
 */
final class ServerPauses {

    static final long MIN_MS = 150L;
    private static final long MIN_NANOS = MIN_MS * 1_000_000L;
    private static final long TICK_NANOS = 50_000_000L;
    private static final int CAPACITY = 16;

    private final long[] start = new long[CAPACITY];
    private final long[] end = new long[CAPACITY];
    private int next;
    private int count;
    private long lastSentNanos = Long.MIN_VALUE;

    void onSent(long nanos) {
        if (lastSentNanos != Long.MIN_VALUE && nanos - lastSentNanos >= MIN_NANOS) {
            start[next] = lastSentNanos + TICK_NANOS;
            end[next] = nanos;
            next = (next + 1) % CAPACITY;
            count = Math.min(CAPACITY, count + 1);
        }
        lastSentNanos = nanos;
    }

    /** When the last own transaction was written ({@code Long.MIN_VALUE} before the first). */
    long lastSentNanos() {
        return lastSentNanos;
    }

    /** See {@link LatencyTracker#serverPausedNanos}. */
    long between(long from, long to) {
        long total = 0L;
        for (int k = 0; k < count; k++) {
            total += Math.max(0L, Math.min(to, end[k]) - Math.max(from, start[k]));
        }
        if (lastSentNanos != Long.MIN_VALUE && to - lastSentNanos >= MIN_NANOS) {
            total += Math.max(0L, to - Math.max(from, lastSentNanos + TICK_NANOS));
        }
        return total;
    }
}
