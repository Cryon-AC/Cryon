package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.MinWindow;

/**
 * How late the client's ticks come by its own clock of 50 ms: later with slower frames, with a slower way up, and with a
 * client that holds its own packets, but not with one that holds the server's. Only differences mean anything, and only
 * while no tick was lost in between. O(1), no allocation.
 *
 * <p>A 1.9+ client sends nothing for a tick it stood still in ({@link PlayerContext#skipsTicks}). After such a gap the clock
 * goes on with as many ticks as fit best, and does not see a packet that waited meanwhile. If there were fewer, the ticks
 * after it come before they are due, which none can: then they are taken back. A player that slides on from its last move
 * sends the next tick ({@link com.rajozost.anticheat.core.TickSpans#slidOn}), so its clock sees every wait.
 */
final class OwnClock {

    private static final double MS = 1e6;
    private static final int TICK_MS = 50;
    /** A frame makes up for ten ticks at most, the rest is lost: the clock starts over. */
    private static final int MOST_BEHIND_MS = 9 * TICK_MS;
    /** A client that stands still sends its position every 20th tick. */
    private static final int MOST_IDLE_MS = 24 * TICK_MS;
    /** Ticks are early by the earliest of this long, and taken back for as long after they were counted. */
    private static final long FLOOR_NANOS = 2_000_000_000L;
    private static final long ASSUMED_NANOS = 1_000_000_000L;

    private boolean started;
    private long start;
    private long last;
    private long ticks;
    private double late;
    private final MinWindow floor = new MinWindow(FLOOR_NANOS);
    /** Of the last ticks, those that were counted and may not have been. */
    private long assumed;
    private long assumedAt;

    /** Reads a tick. True if it is on the same clock as the one before. */
    boolean onTick(PlayerContext player, long nanos) {
        double since = (nanos - last) / MS;
        boolean idled = player.spans().tickGap() > 0 && !player.spans().slidOn();
        last = nanos;
        if (!started || since >= (idled ? MOST_IDLE_MS : MOST_BEHIND_MS)) {
            startOver(nanos);
            return false;
        }
        long ran = idled ? Math.max(1L, Math.round(since / TICK_MS)) : 1L;
        ticks += ran;
        late = (nanos - start) / MS - ticks * (double) TICK_MS;
        // A flying packet for the use of an item looks like a tick, and is none.
        long unsure = ran - 1 + (player.tickMaybeUse() ? 1 : 0);
        if (unsure > 0) {
            assumed += unsure;
            assumedAt = nanos;
        } else if (assumed > 0 && nanos - assumedAt > ASSUMED_NANOS) {
            assumed = 0;
        }
        if (assumed > 0) {
            takeBack(Math.round((floor.min(nanos) / MS - late) / TICK_MS));
        }
        floor.add(nanos, (long) (late * MS));
        return true;
    }

    private void takeBack(long early) {
        long over = Math.min(assumed, early);
        if (over > 0) {
            assumed -= over;
            ticks -= over;
            late += over * (double) TICK_MS;
        }
    }

    private void startOver(long nanos) {
        started = true;
        start = nanos;
        ticks = 0;
        late = 0.0D;
        assumed = 0;
        floor.restart(FLOOR_NANOS);
        floor.add(nanos, 0L);
    }

    /** The last tick's lateness against the first of this clock (ms). */
    float late() {
        return (float) late;
    }

    /** Whether every tick of the last second was counted for sure. */
    boolean sure() {
        return assumed == 0;
    }
}
