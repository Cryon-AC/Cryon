package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.SkippedTicks;

/**
 * A moment on a connection, and how many ticks a client that skips idle ticks ({@link Protocols#skipsTicks}) may have
 * run since without a flying packet. For checks that measure a time in client ticks: the flying packets since the mark
 * are the fewest it can be, {@link #skipped} more the most.
 *
 * <p>Summing {@link PlayerContext#tickGap} over the spans counts a late packet's delay once per span: each span alone may
 * have held a tick, but not all of them. Over the whole range the client's clock bounds them together: every skipped
 * tick moves its flying packets 50 ms back against their count for good, so there are at most as many as this packet
 * came later than the earliest of the packets up to the mark ({@link SkippedTicks#floor}), plus the slack of
 * {@link SkippedTicks#bound}, which for one span is the same number. The smaller of the two holds; a span nothing bounds
 * (the translator's idle filler) leaves the range unbounded. Always 0 for a client that ends every tick with a packet.
 *
 * <p>Mutable, so a check allocates its marks once. Network thread.
 */
public final class TickMark {

    private long gaps;
    private double floor;

    /** Marks now: any time between two flying packets, or in a tick listener for the time after its packet. */
    public void set(PlayerContext player) {
        gaps = player.tickGaps();
        floor = player.skipFloor();
    }

    public void set(TickMark other) {
        gaps = other.gaps;
        floor = other.floor;
    }

    /**
     * In a tick listener: the most ticks beyond the flying packets the client may have run from the mark to the one being
     * handled; at least {@link PlayerContext#UNBOUNDED_GAP} when nothing bounds them.
     */
    public long skipped(PlayerContext player) {
        long sum = player.tickGaps() - gaps;
        if (sum <= 0L || sum >= PlayerContext.UNBOUNDED_GAP) {
            return Math.max(0L, sum);
        }
        long byClock = (long) Math.floor((player.skipClock() - floor + SkippedTicks.SLACK_NANOS)
                / SkippedTicks.TICK_NANOS);
        return Math.max(0L, Math.min(sum, byClock));
    }
}
