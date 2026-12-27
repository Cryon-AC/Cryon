package com.rajozost.anticheat.core.check.lag;

/**
 * What a client's answers show about the length of its frames, for the checks that read a late answer as a held one.
 *
 * <p>A 1.8.9 client answers the server's transactions at the start of a frame and then runs the ticks that are due
 * ({@code Minecraft.runGameLoop}), so an answer waits for the next frame. At 20 fps or less every frame runs a tick: the
 * answer waits up to a whole tick, and the flying packet of its frame follows at once. A client with shorter frames also
 * answers in frames that run no tick, well before the next flying packet. A 1.7 client handles packets inside its tick:
 * its answers wait for the tick at any frame rate, and it always looks like the first kind.
 *
 * <p>O(1) per packet, no allocation. Not thread safe: only the connection's network thread.
 */
public final class AnswerFrames {

    /** Answered ticks remembered (flying packets with an answer since the one before): the client's last 0.4 s. */
    static final int TICKS = 8;
    /**
     * This many of them well after their answer show frames without a tick. One can be jitter that split an answer from
     * the flying packet written right behind it.
     */
    static final int MIN_BETWEEN = 2;
    private static final long MS = 1_000_000L;
    private static final long TICK_MS = 50L;

    /** Per answered tick: whole ms from the last answer to the flying packet after it, one byte each, newest lowest. */
    private long delays;
    private long lastAnswer;
    private boolean answered;

    public void onAnswer(long nanos) {
        lastAnswer = nanos;
        answered = true;
    }

    public void onTick(long nanos) {
        if (answered) {
            answered = false;
            delays = delays << 8 | Math.max(0L, Math.min(0xFFL, (nanos - lastAnswer) / MS));
        }
    }

    /**
     * True if the client's last answers show frames that ran no tick: its frames are shorter than a tick now, so none of
     * them kept an answer waiting for a whole tick. {@code jitterNanos}: how far the line may split two packets the
     * client wrote together. {@code skips}: the client sends no tick while it idles
     * ({@link com.rajozost.anticheat.core.PlayerContext#skipsTicks}), so only a tick less than one after the answer
     * shows that the answer's frame ran none.
     */
    public boolean betweenTicks(long jitterNanos, boolean skips) {
        long jitter = jitterNanos / MS;
        long most = skips ? TICK_MS - jitter : Long.MAX_VALUE;
        int between = 0;
        for (long d = delays; d != 0L; d >>>= 8) {
            long delay = d & 0xFFL;
            between += delay > jitter && delay < most ? 1 : 0;
        }
        return between >= MIN_BETWEEN;
    }
}
