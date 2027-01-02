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
 * was alone, because answers are only written between frames. Both answers must be fast ones, or the line may have kept
 * the tick waiting as well. While no tick shows the clock, the last ones that did still count.
 *
 * <p>O(1) amortised per packet, no allocation. Not thread safe: only the connection's network thread.
 */
final class TickDue {

    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;
    private static final long WORK_WINDOW_NANOS = 1_500L * MS;
    /** The clock is read from the ticks of the last 1.5 s that show it, but from at least 6 of them. */
    private static final int WINDOW_TICKS = 30;
    private static final int MAX_AGED_TICKS = 5;
    /** Nothing is known before this many ticks alone in their frame, this many of them between fast answers. */
    static final int MIN_TICKS = 40;
    private static final int MIN_FAST_TICKS = 3;
    /** Farther behind its clock the client may lose ticks (vanilla: over ten in a frame), and then its clock moves. */
    static final long MAX_BEHIND_NANOS = 250L * MS;
    /**
     * An answer this much slower than the fastest of the last minute shows a line that keeps the ticks waiting, too: an
     * upload fills it for seconds, and a router may still send the bare acknowledgements past them.
     */
    private static final long SLOWER_NANOS = 25L * MS;
    private static final long ROUND_TRIPS_NANOS = 60_000L * MS;
    /**
     * A tick no later than this shows the clock whatever the answers do: one that runs slow (vanilla's may, by 1 %) moves
     * on by 15 ms in {@link #WINDOW_TICKS} while a client holds its answers. A line that fills does it faster.
     */
    private static final long NEAR_NANOS = 35L * MS;
    /** The most the work before a flying packet is taken for. */
    private static final long MAX_WORK_NANOS = TICK_NANOS;
    /** What the line and the frames may add: 1.5 times what they usually do, between these. */
    static final long MIN_MARGIN_NANOS = 15L * MS;
    static final long MAX_MARGIN_NANOS = 35L * MS;
    /**
     * A line that usually keeps the ticks waiting longer than this (much loss at a high ping, every packet behind a lost
     * one) rarely lets one through in time, so the soonest one shows the clock too late.
     */
    static final long MAX_LATE_NANOS = TICK_NANOS;
    /** A 1.7 client's socket keeps them waiting itself ({@link SocketAcks}). */
    static final long MAX_GATHERED_LATE_NANOS = 75L * MS;
    static final long STEADY_MS = 400;
    private static final long STEADY_NANOS = STEADY_MS * MS;
    private static final long BURST_NANOS = TICK_NANOS / 2L;
    /** After this long without a tick the whole computer may have stood still. */
    private static final long STOOD_NANOS = 150L * MS;
    /** Frames and jitter alone make a tick come later than the soonest one by up to about half of this. */
    private static final long FULL_UPLOAD_NANOS = 100L * MS;
    private static final double LATE_SHARE = 1.5D;
    private static final double LATE_WEIGHT = 1.0D / 64.0D;

    /** Arrival of each tick less the ticks before it: lowest for the one soonest after its turn. */
    private final MinWindow offsets = new MinWindow(WINDOW_TICKS);
    /** From an answer to the next flying packet: at least the work a tick does before it sends one. */
    private final MinWindow work = new MinWindow(WORK_WINDOW_NANOS);
    private final MinWindow roundTrips = new MinWindow(ROUND_TRIPS_NANOS);
    private long ticks;
    /** The ticks alone in their frame so far, and those of them in {@link #offsets}. */
    private int alone;
    private int shown;
    /** The tick that showed the clock last, and the time in ticks that {@link #offsets} has seen. */
    private long lastShown;
    private long age;
    private long lastAnswer;
    private boolean answered;
    /** The last answer was as fast as they can be: nothing waited in the line in front of it. */
    private boolean fast;
    /** The last tick: its offset, and whether a fast answer came just before it. */
    private long lastOffset;
    private boolean fastBefore;
    /** How late the ticks usually come, in ns. */
    private double usuallyLate;
    private boolean legacy;
    private long due = Stamps.NEVER;
    /** The last tick: when it came and how late. */
    private long last = Stamps.NEVER;
    private long late;
    /** When the last of the ticks came that followed the last such stop at once. */
    private long resumed = Stamps.NEVER;
    /** The least of it in the last {@link #STEADY_MS} ms. */
    private final MinWindow lates = new MinWindow(STEADY_NANOS);
    /** When the tick before it came. */
    private long previous = Stamps.NEVER;
    /** When three ticks last came together. */
    private long burst = Stamps.NEVER;
    /** When they last did with nothing left waiting behind them. */
    private long emptied = Stamps.NEVER;

    void onAnswer(long nanos, long roundTrip) {
        lastAnswer = nanos;
        answered = true;
        roundTrips.add(nanos, roundTrip);
        fast = roundTrip <= roundTrips.min(nanos) + SLOWER_NANOS;
    }

    /**
     * @param next   it is the tick right after the last one, not after ticks that a 1.9+ client did not send
     * @param legacy a 1.7 client
     */
    void onTick(long nanos, boolean next, boolean legacy) {
        this.legacy = legacy;
        if (!next) {
            restart();
        }
        ticks++;
        long offset = nanos - ticks * TICK_NANOS;
        if (answered) {
            work.add(nanos, nanos - lastAnswer);
            alone++;
            boolean near = shown > 0 && lastOffset - offsets.min(age) <= NEAR_NANOS;
            if (fast && fastBefore || near) {
                shown++;
                age += Math.min(MAX_AGED_TICKS, ticks - lastShown);
                lastShown = ticks;
                offsets.add(age, lastOffset);
            }
        }
        lastOffset = offset;
        fastBefore = answered && fast;
        answered = false;
        late = shown == 0 ? 0L : Math.max(0L, offset - offsets.min(age));
        if (previous != Stamps.NEVER && nanos - previous < BURST_NANOS) {
            burst = nanos;
            if (late < FULL_UPLOAD_NANOS) {
                emptied = nanos;
            }
        }
        if (last != Stamps.NEVER && (nanos - last >= STOOD_NANOS || last == resumed && nanos - last < BURST_NANOS)) {
            resumed = nanos;
        }
        previous = last;
        last = nanos;
        lates.add(nanos, late);
        usuallyLate += (Math.min(late, MAX_BEHIND_NANOS) - usuallyLate) * LATE_WEIGHT;
        due = alone < MIN_TICKS || shown < MIN_FAST_TICKS || late > MAX_BEHIND_NANOS
                || usuallyLate > (legacy ? MAX_GATHERED_LATE_NANOS : MAX_LATE_NANOS) ? Stamps.NEVER
                : nanos - late - Math.min(MAX_WORK_NANOS, work.min(nanos));
    }

    private void restart() {
        ticks = 0;
        alone = 0;
        shown = 0;
        lastShown = 0;
        offsets.restart(WINDOW_TICKS);
        work.restart(WORK_WINDOW_NANOS);
        answered = false;
        fastBefore = false;
    }

    /**
     * When the last tick that arrived was due: when its flying packet could have been here at the earliest. The frame that
     * ran it began no earlier. {@link Stamps#NEVER} if not known.
     */
    long dueNanos() {
        return due;
    }

    /**
     * True if the last tick was due while no tick came for a while: one of those the client catches up on. If its whole
     * computer stood still (a garbage collection, too much to do), its network thread did as well, and the frame that runs
     * them may begin before that thread has read what came meanwhile.
     */
    boolean caughtUp() {
        return resumed != Stamps.NEVER && due != Stamps.NEVER && due - resumed <= 0L;
    }

    /**
     * How late the last tick came by that clock, or the next one is that has not come at {@code nanos}, if a full upload
     * can have kept it waiting; else 0, also if nothing shows the clock. If three came at once in the last {@value
     * #STEADY_MS} ms, every one of them must have come late: an upload fills the line again before it is empty, and a frame
     * that ran several ticks sends them behind it, while a client or a line that holds them back lets them all go.
     */
    long steadyLateNanos(long nanos) {
        if (shown == 0) {
            return 0L;
        }
        long overdue = Math.max(0L, nanos - last - TICK_NANOS);
        long least = burst != Stamps.NEVER && last - burst < STEADY_NANOS ? lates.min(last) : late;
        return least + overdue < FULL_UPLOAD_NANOS ? 0L : late + overdue;
    }

    /** The line, or the client, last let everything go that it had kept waiting; {@link Stamps#NEVER} if never. */
    long emptiedNanos() {
        return emptied;
    }

    /**
     * How far {@link #dueNanos} may be too late: more for a client whose frames or line keep its ticks waiting. Not in it: a
     * computer that needs just over 50 ms for a frame with a tick runs one tick in some frames and two in others, and the
     * ones alone in theirs are then all late by up to a tick's work.
     */
    long marginNanos() {
        return Math.max(MIN_MARGIN_NANOS, Math.min(MAX_MARGIN_NANOS, (long) (usuallyLate * LATE_SHARE)));
    }
}
