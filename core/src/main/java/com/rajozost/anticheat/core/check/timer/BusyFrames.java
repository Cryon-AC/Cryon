package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Frames whose ticks take a busy client longer than the 50 ms the game gives them. The client answers between frames, so
 * the first tick of such a frame shows all the time the frame before it took, and the ticks that make up for it come
 * slowly, without a new answer: until the last one the client looks slow. Ten ticks are the most a frame runs; what else
 * was due is lost.
 *
 * <p>TimerB waits for the end of a frame that may be one. An eleventh tick without a new answer proves that it was none,
 * and so does a view that turns in it: a client reads its mouse once a frame, after its ticks. What TimerB waited for is
 * judged then. A cheat that keeps its answers back and does not turn looks the same, so without a turn between two frames
 * in the last {@link #SHOWN_NANOS} only {@link #MOST_NANOS} of frames in which the player moves are waited for, and a
 * {@link #SHARE}th of the time after that.
 *
 * <p>1.7 answers in every tick, so there a turn begins the frame.
 */
final class BusyFrames {

    private static final long MOST_NANOS = 5_000_000_000L;
    private static final long SHARE = 10L;
    /** Ten ticks' time, less what the line may take off it. */
    private static final long FULL_NANOS = 450_000_000L;
    private static final long NOTHING = Long.MIN_VALUE / 2;
    /** So long a turn between two frames shows that the client's frames are the ones its answers begin. */
    private static final long SHOWN_NANOS = 10_000_000_000L;

    /** The ticks since the last new answer, the last tick before them, and TimerB's balance after that one. */
    private int ticks;
    /** Ticks that may have come without a packet of their own. */
    private int unseen;
    private long since;
    private long before;
    /** The longest any of them took. */
    private long longest;
    /** The view and the place at the last tick, and whether the player moved in this frame. */
    private float yaw;
    private float pitch;
    private double x;
    private double y;
    private double z;
    private boolean moves;
    /** The view turned between two frames, never in one, until this time: a client reads its mouse once a frame. */
    private long shownUntil;
    private boolean shown;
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
        shown = false;
        waits = false;
        needed = false;
        endless = false;
        refilled = nanos;
    }

    /** Every tick: what it shows of the player. Returns whether the view turned since the last one. */
    boolean sees(SelfState self) {
        boolean turned = self.yaw() != yaw || self.pitch() != pitch;
        moves |= self.x() != x || self.y() != y || self.z() != z;
        yaw = self.yaw();
        pitch = self.pitch();
        x = self.x();
        y = self.y();
        z = self.z();
        return turned;
    }

    /**
     * A new frame's first tick, {@code gap} after the last one. Returns what is left of TimerB's {@code balance} without
     * the time that the frame before it lost.
     */
    long begins(long nanos, long gap, long balance, boolean turns, boolean skips) {
        long length = nanos - gap - since;
        // A client that skips idle ticks may have run ten where fewer came, if there was time for them.
        boolean full = ticks + unseen >= FastTicks.CATCH_UP_TICKS || skips && length >= FULL_NANOS;
        boolean lost = waits && full && balance > before;
        endless = waits && !steady && nanos - since > FreezeDip.GAP_NANOS && longest <= length / 2;
        left = Math.min(MOST_NANOS, left + (nanos - refilled) / SHARE);
        refilled = nanos;
        if (turns) {
            shown = true;
            shownUntil = nanos + SHOWN_NANOS;
        }
        shown &= nanos - shownUntil < 0L;
        if ((needed || lost || endless) && moves && !shown) {
            left -= length;
        }
        moves = false;
        waits = left > 0L || shown;
        needed = false;
        ticks = 1;
        unseen = 0;
        longest = gap;
        since = nanos - gap;
        before = lost ? before : balance;
        most = NOTHING;
        return before;
    }

    /** A tick of this frame may have sent no packet of its own. */
    void unseen() {
        unseen++;
    }

    /** One more tick of the frame. */
    void goesOn(long gap, boolean turns) {
        longest = Math.max(longest, gap);
        shown &= !turns;
        if (++ticks > FastTicks.CATCH_UP_TICKS || turns) {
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
