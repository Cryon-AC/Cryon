package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * When the client's last tick was due by the client's own clock, on the server's clock.
 *
 * <p>Minecraft runs a tick for every 50 ms: late by the wait for its frame, never early, and a late one does not move the
 * ones after it. So the tick that came soonest after its turn shows the clock, and every other one was due whole ticks
 * before or after it, whatever the frame or the line then did to it. The frame that ran a tick began after the tick was
 * due, and it began with everything the client had received ({@code Minecraft.runGameLoop}).
 *
 * <p>Only ticks alone in their frame show the clock: a frame runs a single tick when no other one was due. A slow computer
 * that needs 100 ms for a frame runs two in each, never the first one in time. An answer before and after a tick shows it
 * was alone, because answers are only written between frames. While no tick is, the last ones that were still count.
 *
 * <p>O(1) amortised per packet, no allocation. Not thread safe: only the connection's network thread.
 */
final class TickDue {

    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;
    private static final long WORK_WINDOW_NANOS = 1_500L * MS;
    /**
     * The clock is read from the last ticks that show it: 20 s when all do, longer for a client that falls behind. While
     * an upload fills the player's line every tick waits in it, for seconds, and a router may still send the bare
     * acknowledgements past them. The clock itself does not move in that time.
     */
    private static final int WINDOW_TICKS = 400;
    /** Nothing is known before this many of them. */
    static final int MIN_TICKS = 40;
    /** Farther behind its clock the client may lose ticks (vanilla: over ten in a frame), and then its clock moves. */
    static final long MAX_BEHIND_NANOS = 250L * MS;
    /** Answers this much slower than before the clock was lost: a line that now keeps the ticks waiting, too. */
    private static final long SLOWER_NANOS = 25L * MS;
    private static final long ROUND_TRIPS_NANOS = 20_000L * MS;
    /** The most the work before a flying packet is taken for. */
    private static final long MAX_WORK_NANOS = TICK_NANOS;
    static final long MIN_MARGIN_NANOS = 15L * MS;
    static final long MAX_MARGIN_NANOS = 35L * MS;
    /**
     * A line that usually keeps the ticks waiting longer than this (much loss at a high ping, every packet behind a lost
     * one) rarely lets one through in time, so the soonest one shows the clock too late.
     */
    static final long MAX_LATE_NANOS = TICK_NANOS;
    /** A 1.7 client's socket keeps them waiting itself ({@link SocketAcks}). */
    static final long MAX_GATHERED_LATE_NANOS = 75L * MS;
    private static final double LATE_SHARE = 1.5D;
    private static final double LATE_WEIGHT = 1.0D / 64.0D;

    /** Arrival of each tick less the ticks before it: lowest for the one soonest after its turn. */
    private final MinWindow offsets = new MinWindow(WINDOW_TICKS);
    /** From an answer to the next flying packet: at least the work a tick does before it sends one. */
    private final MinWindow work = new MinWindow(WORK_WINDOW_NANOS);
    private final MinWindow roundTrips = new MinWindow(ROUND_TRIPS_NANOS);
    /** The fastest answer before the clock was lost, or -1: ticks show the new one once an answer is as fast again. */
    private long fastBefore = -1L;
    private long ticks;
    /** The ticks in {@link #offsets} so far. */
    private int shown;
    private long lastAnswer;
    private boolean answered;
    /** The last tick: its offset, and whether an answer came just before it. */
    private long lastOffset;
    private boolean answeredBefore;
    /** How late the ticks usually come, in ns. */
    private double usuallyLate;
    private boolean legacy;
    private long due = Stamps.NEVER;

    void onAnswer(long nanos, long roundTrip) {
        lastAnswer = nanos;
        answered = true;
        roundTrips.add(nanos, roundTrip);
        if (roundTrip <= fastBefore + SLOWER_NANOS) {
            fastBefore = -1L;
        }
    }

    /**
     * @param next   it is the tick right after the last one, not after ticks that a 1.9+ client did not send
     * @param legacy a 1.7 client
     */
    void onTick(long nanos, boolean next, boolean legacy) {
        this.legacy = legacy;
        if (!next) {
            restart(nanos);
        }
        ticks++;
        long offset = nanos - ticks * TICK_NANOS;
        if (answered) {
            work.add(nanos, nanos - lastAnswer);
            if (answeredBefore) {
                offsets.add(++shown, lastOffset);
            }
        }
        lastOffset = offset;
        answeredBefore = answered;
        answered = false;
        long late = Math.max(0L, offset - offsets.min(shown));
        usuallyLate += (Math.min(late, MAX_BEHIND_NANOS) - usuallyLate) * LATE_WEIGHT;
        due = shown < MIN_TICKS || fastBefore >= 0L || late > MAX_BEHIND_NANOS
                || usuallyLate > (legacy ? MAX_GATHERED_LATE_NANOS : MAX_LATE_NANOS) ? Stamps.NEVER
                : nanos - late - Math.min(MAX_WORK_NANOS, work.min(nanos));
    }

    private void restart(long nanos) {
        long fast = roundTrips.min(nanos);
        if (fastBefore < 0L && fast > 0L) {
            fastBefore = fast;
        }
        ticks = 0;
        shown = 0;
        offsets.restart(WINDOW_TICKS);
        work.restart(WORK_WINDOW_NANOS);
        answered = false;
        answeredBefore = false;
    }

    /**
     * When the last tick that arrived was due: when its flying packet could have been here at the earliest. The frame that
     * ran it began no earlier. {@link Stamps#NEVER} if not known.
     */
    long dueNanos() {
        return due;
    }

    /** How far {@link #dueNanos} may be too late: more for a client whose frames or line keep its ticks waiting. */
    long marginNanos() {
        return Math.max(MIN_MARGIN_NANOS, Math.min(MAX_MARGIN_NANOS, (long) (usuallyLate * LATE_SHARE)));
    }
}
