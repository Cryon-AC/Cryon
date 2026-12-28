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
 * <p>TimerB waits for the end of a frame that may be one. An eleventh tick without a new answer proves that it was none
 * (unless the ten before it came at once: then it is the next frame's), and so does a view that turns in it: a client
 * reads its mouse once a frame, after its ticks. What TimerB waited for is judged then. A slow timer that keeps its
 * answers back for ten ticks at a time looks the same only while its player never moves the mouse within them.
 *
 * <p>1.7 answers in every tick, so there only a turn shows where a frame begins: ticks without one may be any number of
 * frames. Two turns less than ten ticks apart leave no room for a busy one between them.
 */
final class BusyFrames {

    /** Ten ticks' time, less what the line may take off it. */
    private static final long FULL_NANOS = 450_000_000L;
    /**
     * Ten ticks that catch up at once take no longer, but for one wait on the line: the frame after them may begin before
     * the next answer.
     */
    private static final long BURST_NANOS = 100_000_000L;
    private static final long NOTHING = Long.MIN_VALUE / 2;

    /** The ticks since the last new answer, the last tick before them, and TimerB's balance after that one. */
    private int ticks;
    /** Ticks that may have come without a packet of their own. */
    private int unseen;
    private long since;
    private long before;
    /** 1.7: the ticks before those were more than one frame's. */
    private boolean several;
    /** The longest any of them took, and any after the first. */
    private long longest;
    private long longestAfter;
    /** 1.7: the last ten ticks, and the longest that ten in a row took since the view turned. */
    private final long[] lastTicks = new long[FastTicks.CATCH_UP_TICKS];
    private long longestTen;
    /** The view at the last tick. */
    private float yaw;
    private float pitch;
    /** This frame may still be a busy one. */
    private boolean waits;
    /** The most TimerB would have judged in this frame while it was waited for. */
    private long most = NOTHING;
    /** Up to 1.12.1: the frame before this one took over a second in ticks. */
    private boolean endless;
    private boolean steady;
    private boolean legacy;

    void start(int protocol) {
        steady = Protocols.steadyTimer(protocol);
        legacy = Protocols.legacy(protocol);
        ticks = 0;
        waits = legacy;
        several = false;
        endless = false;
    }

    /** Every tick: whether the view turned since the last one. */
    boolean turns(SelfState self) {
        boolean turned = self.yaw() != yaw || self.pitch() != pitch;
        yaw = self.yaw();
        pitch = self.pitch();
        return turned;
    }

    /**
     * A new frame's first tick, {@code gap} after the last one. Returns what is left of TimerB's {@code balance} without
     * the time that the frame before it lost.
     */
    long begins(long nanos, long gap, long balance, boolean skips) {
        long length = nanos - gap - since;
        // A client that skips idle ticks may have run ten where fewer came, if there was time for them.
        boolean full = ticks + unseen >= FastTicks.CATCH_UP_TICKS || skips && length >= FULL_NANOS;
        boolean lost = waits && full && balance > before;
        endless = waits && !steady && (ticks > FastTicks.CATCH_UP_TICKS ? longestTen
                : nanos - since) > FreezeDip.GAP_NANOS && longest <= length / 2;
        longestTen = 0L;
        several = waits && ticks > FastTicks.CATCH_UP_TICKS;
        lastTicks[0] = nanos;
        ticks = 1;
        waits = true;
        unseen = 0;
        longest = gap;
        longestAfter = 0L;
        since = nanos - gap;
        most = NOTHING;
        long left = lost ? before : balance;
        before = several ? before : left;
        return left;
    }

    /** The ten ticks before this one were a whole frame, though no answer came since. */
    boolean followsBurst(long nanos) {
        return !legacy && ticks == FastTicks.CATCH_UP_TICKS && nanos - lastTicks[0] - longestAfter <= BURST_NANOS;
    }

    /** A tick of this frame may have sent no packet of its own. */
    void unseen() {
        unseen++;
    }

    /** One more tick of the frame. */
    void goesOn(long nanos, long gap, boolean turns) {
        longest = Math.max(longest, gap);
        longestAfter = Math.max(longestAfter, gap);
        int slot = ticks++ % FastTicks.CATCH_UP_TICKS;
        if (ticks > FastTicks.CATCH_UP_TICKS) {
            longestTen = Math.max(longestTen, nanos - lastTicks[slot]);
        }
        lastTicks[slot] = nanos;
        waits &= !turns && (legacy || ticks <= FastTicks.CATCH_UP_TICKS);
    }

    /** This frame, at its first tick, got no time for the one before it, and the timer runs slow from now on. */
    boolean afterEndless() {
        return ticks == 1 && endless;
    }

    /** The most the balance can be at this tick: what one of several frames lost shows at the first tick after them. */
    long atMost() {
        return ticks == 1 && several ? before : Long.MAX_VALUE;
    }

    /** What TimerB judges at this tick for a client {@code behind} its clock. */
    long judged(long behind) {
        if (!waits) {
            return Math.max(most, behind);
        }
        most = Math.max(most, behind);
        return Math.min(before, behind);
    }

    /** TimerB counts a missing tick as sent. */
    void sent(long nanos) {
        before -= nanos;
        most -= nanos;
    }
}
