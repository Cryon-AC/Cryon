package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * How late the client's ticks come by its own clock of 50 ms: later with slower frames, with a slower way up, and with a
 * client that holds its own packets, but not with one that holds the server's. Only differences mean anything, and only
 * while no tick was lost in between ({@link #broke}). O(1), no allocation.
 */
final class OwnClock {

    private static final double MS = 1e6;
    private static final int TICK_MS = 50;
    /** A frame makes up for ten ticks at most, the rest is lost: the clock starts over. */
    private static final int MOST_BEHIND_MS = 9 * TICK_MS;

    private boolean started;
    private long start;
    private long last;
    private long ticks;
    private double late;

    /** Reads a tick. True if it is on the same clock as the one before. */
    boolean onTick(PlayerContext player, long nanos) {
        boolean goesOn = started && player.spans().tickGap() == 0 && (nanos - last) / MS < MOST_BEHIND_MS;
        last = nanos;
        if (!goesOn) {
            started = true;
            start = nanos;
            ticks = 0;
            late = 0.0D;
            return false;
        }
        ticks++;
        late = (nanos - start) / MS - ticks * (double) TICK_MS;
        return true;
    }

    /** The last tick's lateness against the first of this clock (ms). */
    float late() {
        return (float) late;
    }
}
