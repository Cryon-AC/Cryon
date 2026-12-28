package com.rajozost.anticheat.core.check.velocity;

/**
 * How long the hand had for the clicks and keys of a tick. The client reads them all in the first tick of a frame, so
 * they are the ones since the last frame that ran a tick: about 50 ms at 20 fps and more. Under 20 fps, or after a
 * frame that hangs, the first tick has the time of the whole frame, and the ticks after it in the same frame have none.
 * A knockback is always handled right before a first tick, and a long frame receives more of them than a short one: in
 * its tick a hand does something more often than beside it. O(1), no allocation; network thread.
 *
 * <p>A client that skips idle ticks sends nothing for them, which looks like one long frame. But every frame that got a
 * transaction answers it, so the last answer before the tick's own frame shows how long that frame was at most.
 */
final class InputTime {

    private static final long TICK_NANOS = 50_000_000L;
    /** No tick was skipped in a wait up to this: two frames at 25 fps, with a tick in the second, are 80 ms. */
    private static final long ONE_TICK_NANOS = 85_000_000L;
    /** What a client sends in one frame arrives within this. */
    private static final long SAME_FRAME_NANOS = 5_000_000L;
    private static final long NONE = Long.MIN_VALUE;

    private long lastTick = NONE;
    private long lastAnswer = NONE;
    /** The last answer of a frame before that one's. */
    private long answerBefore = NONE;
    private long gap;

    void onAnswer(long nanos) {
        if (lastAnswer < nanos - SAME_FRAME_NANOS) {
            answerBefore = lastAnswer;
        }
        lastAnswer = nanos;
    }

    /** The time for the clicks and keys of the tick that ended with the packet of {@code nanos}. */
    long onTick(long nanos, boolean skipsTicks) {
        gap = lastTick == NONE ? 0L : nanos - lastTick;
        long time = gap;
        long frame = lastAnswer < nanos - SAME_FRAME_NANOS ? lastAnswer : answerBefore;
        if (skipsTicks && gap > ONE_TICK_NANOS && frame > lastTick + SAME_FRAME_NANOS) {
            time = Math.min(gap, Math.max(TICK_NANOS, nanos - frame));
        }
        lastTick = nanos;
        return time;
    }

    /** The time since the packet before that one: with the ticks skipped in between. */
    long sinceLast() {
        return gap;
    }
}
