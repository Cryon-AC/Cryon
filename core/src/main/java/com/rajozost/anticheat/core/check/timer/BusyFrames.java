package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Frames whose ticks take a busy client longer than the 50 ms the game gives them. The client answers between frames, so
 * the first tick of such a frame shows all the time the frame before it took, and the ticks that make up for it come
 * slowly, without a new answer: until the last one the client looks slow. Ten ticks are the most a frame runs; what else
 * was due is lost.
 *
 * <p>TimerB waits for the end of a frame that may be one. An eleventh tick without a new answer proves that it was none,
 * and then the wait is made up for. A cheat that keeps its answers back looks the same for ten ticks, so only
 * {@link #MOST_NANOS} of such frames are waited for, and a {@link #SHARE}th of the time after that.
 */
final class BusyFrames {

    private static final long MOST_NANOS = 5_000_000_000L;
    private static final long SHARE = 10L;
    private static final long NOTHING = Long.MIN_VALUE / 2;

    /** The ticks since the last new answer, the last tick before them, and TimerB's balance after that one. */
    private int ticks;
    private long since;
    private long before;
    /** The longest any of them took. */
    private long longest;
    /** This frame is waited for, and that it was needed. */
    private boolean waits;
    private boolean needed;
    /** The most TimerB would have judged in this frame while it was waited for. */
    private long most = NOTHING;
    /** Up to 1.12.1: the frame before this one took over a second in ticks. */
    private boolean endless;
    private boolean steady;
    /** How long frames may still be waited for, at {@link #refilled}. */
    private long left = MOST_NANOS;
    private long refilled;

    void start(int protocol, long nanos) {
        steady = Protocols.steadyTimer(protocol);
        ticks = 0;
        waits = false;
        needed = false;
        endless = false;
        refilled = nanos;
    }

    /**
     * A tick {@code gap} after the last one has a new answer, so it is a new frame's first. Returns what is left of
     * TimerB's {@code balance} without the time that the frame before it lost.
     */
    long begins(long nanos, long gap, long balance) {
        long length = nanos - gap - since;
        boolean lost = waits && ticks == FastTicks.CATCH_UP_TICKS && balance > before;
        endless = waits && !steady && nanos - since > FreezeDip.GAP_NANOS && longest <= length / 2;
        left = Math.min(MOST_NANOS, left + (nanos - refilled) / SHARE);
        refilled = nanos;
        if (needed || lost || endless) {
            left -= length;
        }
        waits = left > 0L;
        needed = false;
        ticks = 1;
        longest = gap;
        since = nanos - gap;
        before = lost ? before : balance;
        most = NOTHING;
        return before;
    }

    /** One more tick without a new answer. */
    void goesOn(long gap) {
        longest = Math.max(longest, gap);
        if (++ticks > FastTicks.CATCH_UP_TICKS) {
            waits = false;
        }
    }

    /** This frame, at its first tick, got no time for the one before it, and the timer runs slow from now on. */
    boolean afterEndless() {
        return ticks == 1 && endless;
    }

    /** What TimerB judges at this tick for a client {@code behind} its clock, if over {@code margin} is a failure. */
    long judged(long behind, long margin) {
        if (!waits) {
            return Math.max(most, behind);
        }
        most = Math.max(most, behind);
        needed |= behind > margin && before <= margin;
        return Math.min(before, behind);
    }

    /** TimerB counts a missing tick as sent. */
    void sent(long nanos) {
        before -= nanos;
        most -= nanos;
    }
}
