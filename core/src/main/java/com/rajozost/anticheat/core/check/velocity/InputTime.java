package com.rajozost.anticheat.core.check.velocity;

/**
 * How long the hand had for the clicks and keys of a tick. The client reads them all in the first tick of a frame, so
 * they are the ones since the last frame that ran a tick: about 50 ms at 20 fps and more. Under 20 fps, or after a
 * frame that hangs, the first tick has the time of the whole frame, and the ticks after it in the same frame have none.
 * A knockback is always handled right before a first tick, and a long frame receives more of them than a short one. So
 * the ticks beside a knockback say how often the hand does something in its tick only if they had about as much time
 * ({@link #comparable}). O(1), no allocation; network thread.
 *
 * <p>A client that skips idle ticks sends nothing for them, which looks like one long frame. Which of the two it was is
 * not known: a knockback's tick had up to the whole time since the last packet, a tick beside one at least that of one
 * tick ({@link #atLeast}).
 */
final class InputTime {

    private static final long TICK_NANOS = 50_000_000L;
    /** Two ticks of a client at 20 fps or more are further apart than this. */
    private static final long TWO_TICKS_NANOS = 75_000_000L;
    private static final long NONE = Long.MIN_VALUE;

    private long lastTick = NONE;

    /** The most time the hand had for the tick that ended with the packet of {@code nanos}. */
    long onTick(long nanos) {
        long time = lastTick == NONE ? 0L : nanos - lastTick;
        lastTick = nanos;
        return time;
    }

    /** The least it had, of the most: {@code sure} that the client skipped no tick, the same. */
    static long atLeast(long most, boolean sure) {
        return sure || most <= TWO_TICKS_NANOS ? most : TICK_NANOS;
    }

    /** A tick beside a knockback's had at least three quarters of its time. */
    static boolean comparable(long beside, long knockback) {
        return beside >= knockback - (knockback >> 2);
    }
}
