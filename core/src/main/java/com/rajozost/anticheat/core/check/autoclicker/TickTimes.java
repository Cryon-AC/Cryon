package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.tracking.SkippedTicks;

/**
 * How long the client's last ticks took. A game that froze runs at most ten ticks of the time it lost (none up to 1.12.1
 * after more than a second, and then its timer is slow for some seconds, {@code FreezeDip}), but its next tick gets every
 * click of that time: clicks per tick are no clicks per second there. No allocation.
 */
final class TickTimes {

    private static final int SIZE = 128;
    /** The game reads 50 mouse events a frame, so clicks made in a freeze may come this many ticks after it. */
    private static final int LATE_TICKS = 4;
    /** Ticks of jitter that are no lost time. */
    private static final double JITTER_TICKS = 1.0D;

    /** The timer runs slower than this share only for some seconds after a freeze. */
    private static final double SLOW = 0.05D;

    private final long[] arrivals = new long[SIZE];
    private long count;
    private final FreezeDip dip = new FreezeDip(FreezeDip.HELD_NANOS);
    /** The last gap long enough for a freeze that slows the timer: the tick after it, and when the one before it came. */
    private long frozenTick;
    private long frozenFrom;

    void add(long nanos) {
        long gap = nanos - last(nanos);
        if (gap >= FreezeDip.GAP_NANOS) {
            dip.froze(nanos, gap);
            frozenTick = count;
            frozenFrom = nanos - gap;
        }
        arrivals[(int) (count++ % SIZE)] = nanos;
    }

    /**
     * The client's timer may be slow after a freeze, whose time is lost whole. Not after a hold: the ticks of that time
     * arrive in the end.
     */
    boolean slow() {
        if (frozenTick == 0L) {
            return false;
        }
        long now = arrival(count - 1L);
        return now - frozenFrom - (count - frozenTick) * SkippedTicks.TICK_NANOS >= FreezeDip.GAP_NANOS
                && dip.share(now) > SLOW;
    }

    /** When the last tick came, or {@code nanos} before the first. */
    long last(long nanos) {
        return count == 0L ? nanos : arrival(count - 1L);
    }

    private long arrival(long tick) {
        return arrivals[(int) (tick % SIZE)];
    }

    /**
     * The time (in ticks of 50 ms) the clicks of the last {@code ticks} ticks were made in: those ticks, and what the
     * client lost in them or right before. A line that stalls gives it back when the ticks it held arrive.
     */
    double took(int ticks) {
        long back = Math.min(Math.min(ticks + LATE_TICKS, SIZE - 1), count - 1L);
        double real = (double) (arrival(count - 1L) - arrival(count - 1L - back)) / SkippedTicks.TICK_NANOS;
        return Math.max(ticks, real - (back - ticks) - JITTER_TICKS);
    }
}
