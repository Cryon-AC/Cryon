package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.tracking.SkippedTicks;

/**
 * Arrivals of the client's last flying packets: the time since one bounds the ticks a client can have skipped since
 * ({@link SkippedTicks}), for all spans after it together (the spans' own bounds add up a tick that any of them may
 * hold). O(window), no allocation.
 */
final class TickAnchors {

    /** {@link SkippedTicks#WINDOW} before a click's span, and the span. */
    private static final int SIZE = SkippedTicks.WINDOW + 2;
    private static final int TICK_MS = (int) (SkippedTicks.TICK_NANOS / 1_000_000L);

    private final long[] arrivals = new long[SIZE];
    /** Arrival of the first flying packet: the clocks count from it. */
    private long origin;
    private long now;
    private long count;

    /** A flying packet arrived; it is an anchor for the ones after it from {@link #keep}. */
    void arrive(long nanos) {
        if (count == 0L) {
            origin = nanos;
        }
        now = nanos;
    }

    void keep() {
        arrivals[(int) (count++ % SIZE)] = now;
    }

    /** The number of the flying packet that just arrived. */
    long number() {
        return count;
    }

    private long oldest() {
        return Math.max(0L, count - SIZE);
    }

    /**
     * The most ticks the client can have skipped in the spans since the flying packet before number {@code flying}, by
     * the anchors before it. {@link Integer#MAX_VALUE} without such an anchor.
     */
    int skippedSince(long flying) {
        long most = -1L;
        for (long i = oldest(); i < flying; i++) {
            long ticks = (now - arrivals[(int) (i % SIZE)] + SkippedTicks.SLACK_NANOS) / SkippedTicks.TICK_NANOS;
            most = Math.max(most, ticks - (count - i));
        }
        return most < 0L && flying <= oldest() ? Integer.MAX_VALUE : (int) Math.max(0L, most);
    }

    /** How much later than its tick, counted from the first, packet {@code flying} came ({@link SkippedTicks#clock}). */
    private long clock(long arrival, long flying) {
        return arrival - origin - SkippedTicks.TICK_NANOS * flying;
    }

    /**
     * The least clock of the flying packets before the current span, in ms: how much later than its anchors' ticks a
     * packet may come before the time allows a skipped tick.
     */
    int floorMs() {
        long least = count == 0L ? clock(now, 0L) : Long.MAX_VALUE;
        for (long i = oldest(); i < count; i++) {
            least = Math.min(least, clock(arrivals[(int) (i % SIZE)], i));
        }
        return (int) Math.floorDiv(least, 1_000_000L);
    }

    /**
     * The most ticks the client can have skipped since the anchors before a window's first click ({@code floor}, from
     * {@link #floorMs}): together, its intervals of unknown length are at most that much longer than their shortest (the
     * intervals between two clicks add up to the ticks between the first and the last).
     */
    int skippedSinceFloor(int floor) {
        // 2 ms for the floors' rounding to whole ms.
        long late = Math.floorDiv(clock(now, count), 1_000_000L) - floor + SkippedTicks.SLACK_NANOS / 1_000_000L + 2L;
        return (int) Math.max(0L, Math.min(100L * ClickInterval.MAX_TICKS, Math.floorDiv(late, (long) TICK_MS)));
    }
}
