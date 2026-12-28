package com.rajozost.anticheat.core.check.velocity;

/**
 * How long the hand had for the clicks and keys of a tick. The client reads them all in the first tick of a frame, so
 * they are the ones since the last frame that ran a tick: about 50 ms at 20 fps and more. Under 20 fps, or after a
 * frame that hangs, the first tick has the time of the whole frame, and the ticks after it in the same frame have none.
 * A knockback is always handled right before a first tick, and a long frame receives more of them than a short one. So
 * the ticks beside a knockback say how often the hand does something in its tick only if they had about as much time
 * ({@link #comparable}). O(1), no allocation; network thread.
 *
 * <p>A client that skips idle ticks sends nothing for them, which looks like one long frame. An answer to a transaction
 * in between tells the two apart: it is sent at the start of a frame.
 */
final class InputTime {

    private static final long MS = 1_000_000L;
    /** Two ticks of a client at 20 fps or more are further apart than this. */
    private static final long TWO_TICKS_NANOS = 75L * MS;
    /** An answer this long before a tick was sent in an earlier frame: in the tick's own it takes under 1 ms. */
    private static final long EARLIER_FRAME_NANOS = 10L * MS;
    private static final long NONE = Long.MIN_VALUE;

    private long lastTick = NONE;
    /** The last answer, and the last one that came {@link #EARLIER_FRAME_NANOS} or more before it. */
    private long lastAnswer = NONE;
    private long answerBefore = NONE;

    void onAnswer(long nanos) {
        if (lastAnswer != NONE && nanos - lastAnswer >= EARLIER_FRAME_NANOS) {
            answerBefore = lastAnswer;
        }
        lastAnswer = nanos;
    }

    /**
     * The time the hand had for this tick.
     *
     * @param skips the client sends nothing for a tick in which nothing changed
     */
    long onTick(long nanos, boolean skips) {
        long time = lastTick == NONE ? 0L : nanos - lastTick;
        if (skips && time > TWO_TICKS_NANOS) {
            long frame = lastAnswer != NONE && nanos - lastAnswer >= EARLIER_FRAME_NANOS ? lastAnswer : answerBefore;
            if (frame != NONE && frame > lastTick) {
                time = nanos - frame;
            }
        }
        lastTick = nanos;
        return time;
    }

    /** A tick beside a knockback's had at least three quarters of its time. */
    static boolean comparable(long beside, long knockback) {
        return beside >= knockback - (knockback >> 2);
    }
}
