package com.rajozost.anticheat.core.check.badpackets;

/** Since when the client's flying packets have come without a gap. */
final class TickGaps {

    /** Longest gap between flying packets that still counts as a client that kept ticking. */
    static final int SMOOTH_MS = 110;
    private static final long SMOOTH_NANOS = SMOOTH_MS * 1_000_000L;

    private long last = Long.MIN_VALUE;
    /** Arrival of the first tick after the last gap. */
    private long smoothSince = Long.MIN_VALUE;
    private boolean afterGap;

    void tick(long nanos) {
        boolean gap = last != Long.MIN_VALUE && nanos - last > SMOOTH_NANOS;
        if (gap || last == Long.MIN_VALUE) {
            smoothSince = nanos;
        }
        afterGap = gap || afterGap && nanos - smoothSince <= SMOOTH_NANOS;
        last = nanos;
    }

    long smoothSince() {
        return smoothSince;
    }

    /** A gap ended at most {@link #SMOOTH_MS} ago. */
    boolean afterGap() {
        return afterGap;
    }
}
