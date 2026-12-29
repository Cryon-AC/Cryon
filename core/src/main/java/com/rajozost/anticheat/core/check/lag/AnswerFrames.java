package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.util.Stamps;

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
    /** The most ticks vanilla runs in a frame. */
    private static final int MOST_IN_FRAME = 10;
    /** Ticks that ran behind another one while an answer was held: how many are remembered, and the fewest that tell. */
    static final int GAPS = 16;
    static final int MIN_GAPS = 5;
    /** Only those this long after the tick before it: a frozen computer runs them sooner, an idle tick sends nothing. */
    private static final long MIN_GAP_NANOS = 20L * MS;
    private static final long MAX_GAP_NANOS = 80L * MS;
    /** Only a client that sends every tick shows a longer one. */
    private static final long MAX_GAP_EVERY_TICK_NANOS = 130L * MS;
    /**
     * On average they come 50 ms after it on a client that runs each tick when it is due; sooner on one that catches up,
     * later on one whose ticks need more time than they have.
     */
    private static final long DUE_NANOS = 47L * MS;
    private static final long LATE_NANOS = 53L * MS;
    /**
     * The client reads its mouse once a frame: the view stood still in this many ticks in a row that a held answer waited
     * for, while it turned in {@value #FIRST_TURNS} of the last {@value #TICKS} that came first after an answer.
     */
    static final int STILL = 3;
    static final int FIRST_TURNS = 6;

    /** Per answered tick: whole ms from the last answer to the flying packet after it, one byte each, newest lowest. */
    private long delays;
    private long lastAnswer;
    private boolean answered;
    private long lastTick = Stamps.NEVER;
    /** The ticks since the last answer that may share a frame with the one before: how long after it each came. */
    private final long[] waiting = new long[MOST_IN_FRAME];
    private int waitingTicks;
    /** The last {@link #GAPS} of them that ran while an answer was held, and the sum. */
    private final long[] gaps = new long[GAPS];
    private int gapCount;
    private long gapSum;
    /** Per answered tick, newest lowest: the view turned in it. */
    private int firstTurns;
    /** It turned in a tick since the last answer that was not the first. */
    private boolean turnedLater;
    /** Ticks in a row that ran while an answer was held and did not turn it, up to {@link #STILL}. */
    private int still;

    public void onAnswer(long nanos) {
        lastAnswer = nanos;
        answered = true;
    }

    public void onTick(long nanos) {
        onTick(nanos, false);
    }

    /** {@code turned}: the view turned since the last tick. The client reads its mouse once a frame, so this is a new one. */
    void onTick(long nanos, boolean turned) {
        if (answered) {
            answered = false;
            firstTurns = firstTurns << 1 | (turned ? 1 : 0);
            turnedLater = false;
            delays = delays << 8 | Math.max(0L, Math.min(0xFFL, (nanos - lastAnswer) / MS));
            waitingTicks = 0;
        } else if (turned) {
            turnedLater = true;
            waitingTicks = 0;
        } else if (lastTick != Stamps.NEVER && waitingTicks < waiting.length) {
            waiting[waitingTicks++] = nanos - lastTick;
        }
        lastTick = nanos;
    }

    /**
     * The answer that just arrived was held. True if the frame before it ran several ticks: on a slow computer
     * ({@link #slowTicks}) the answer waited for them. {@code skips}: as for {@link #betweenTicks}.
     */
    boolean onHeld(boolean skips) {
        long most = skips ? MAX_GAP_NANOS : MAX_GAP_EVERY_TICK_NANOS;
        boolean several = waitingTicks > 0;
        for (int i = 0; i < waitingTicks; i++) {
            long gap = waiting[i];
            if (gap >= MIN_GAP_NANOS && gap <= most) {
                int slot = gapCount++ & GAPS - 1;
                gapSum += gap - gaps[slot];
                gaps[slot] = gap;
            }
        }
        still = turnedLater ? 0 : Math.min(STILL, still + waitingTicks);
        turnedLater = false;
        waitingTicks = 0;
        return several;
    }

    /** True once enough ticks ran behind another one while an answer was held to tell a slow computer from a quick one. */
    boolean known() {
        return gapCount >= MIN_GAPS;
    }

    /**
     * True if the client's ticks take most of the time they have, so its frames run several of them. An answer comes
     * between two frames only, and it waits for all the ticks of one. Only the first of those turns the view, and they come
     * right behind each other, as far apart as one takes to run. On a quick computer whose answers are held any tick turns
     * it, and each one runs when it is due, 50 ms after the last.
     */
    boolean slowTicks() {
        int n = Math.min(gapCount, GAPS);
        return still == STILL && Integer.bitCount(firstTurns & (1 << TICKS) - 1) >= FIRST_TURNS
                || n >= MIN_GAPS && (gapSum < DUE_NANOS * n || gapSum > LATE_NANOS * n && overtime(n));
    }

    /** Nearly every gap is longer than a tick: a quick client that is held leaves a long one only now and then. */
    private boolean overtime(int n) {
        int over = 0;
        for (int i = 0; i < n; i++) {
            over += gaps[i] > TICK_MS * MS ? 1 : 0;
        }
        return over * 4 >= n * 3;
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
