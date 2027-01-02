package com.rajozost.anticheat.core.check.scaffold;

/**
 * Since when a client has surely drawn frame after frame. One that sends nothing in an idle tick leaves the same gap when
 * it holds its look for some ticks and when one slow frame runs them all. But the server asks it something every tick,
 * and it answers at the start of a frame: answers a tick apart are frames of their own, a slow frame gives a gap and
 * then several at once. So does a line that holds packets back, and then nothing is known.
 *
 * <p>Network thread, O(1).
 */
final class ShortFrames {

    /** Not at all. */
    static final long NEVER = Long.MAX_VALUE;
    private static final long NONE = Long.MIN_VALUE;
    /** Half a tick less than one, and a frame of 30 a second more. */
    private static final long LEAST = 25_000_000L;
    private static final long MOST = 90_000_000L;

    private long last = NONE;
    private long first = NEVER;

    /** The client answered a transaction. */
    void answered(long nanos) {
        if (last == NONE || nanos - last < LEAST || nanos - last > MOST) {
            first = nanos;
        }
        last = nanos;
    }

    /** At a packet of the client's: the first of the answers that came a tick apart until now, or {@link #NEVER}. */
    long since(long nanos) {
        return last == NONE || nanos - last > MOST ? NEVER : first;
    }
}
