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
    /** Two ticks this far apart show how long one takes: a frozen computer catches up sooner, and a freeze is longer. */
    private static final long MIN_GAP_NANOS = 20L * MS;
    private static final long MAX_GAP_NANOS = 130L * MS;
    /** Frames of several ticks that a held answer waited for: how many are remembered, the fewest that tell, how long. */
    static final int EDGES = 8;
    static final int MIN_EDGES = 3;
    private static final long EDGES_NANOS = 10_000L * MS;
    /** Longer until the next frame's first tick is a freeze or a pause. */
    private static final long LONGEST_EDGE_NANOS = 200L * MS;
    /** The least that a computer whose ticks fill its frames takes for the rest of a frame: it draws one. */
    static final long DRAW_NANOS = 5L * MS;
    /** Ticks that come closer than this behind each other, on average, catch up: a quick client runs one every 50 ms. */
    private static final long DUE_NANOS = 47L * MS;

    /** Per answered tick: whole ms from the last answer to the flying packet after it, one byte each, newest lowest. */
    private long delays;
    private long lastAnswer;
    private boolean answered;
    private long lastTick = Stamps.NEVER;
    /** A tick since the last answer may share a frame with the one before. */
    private boolean behind;
    /** How many of them show how long one takes, and the sum. */
    private int gaps;
    private long gapSum;
    /** The last answer was a held one and waited for such ticks. */
    private boolean released;
    /** The last {@link #EDGES} frames like that: how far apart its ticks came, and how much later the next frame's first one. */
    private final long[] apart = new long[EDGES];
    private final long[] drawn = new long[EDGES];
    private int edgeCount;
    private long lastEdge = Stamps.NEVER;
    /** The view turned in a tick since the last answer that was not the first; and in one the last held answer waited for. */
    private boolean turnedLater;
    private boolean turnedWhileHeld;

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
            turnedLater = false;
            delays = delays << 8 | Math.max(0L, Math.min(0xFFL, (nanos - lastAnswer) / MS));
            if (released && nanos - lastTick <= LONGEST_EDGE_NANOS) {
                onEdge(nanos);
            }
            released = false;
            startFrame();
        } else if (turned) {
            turnedLater = true;
            startFrame();
        } else if (lastTick != Stamps.NEVER) {
            behind = true;
            long gap = nanos - lastTick;
            if (gap >= MIN_GAP_NANOS && gap <= MAX_GAP_NANOS) {
                gaps++;
                gapSum += gap;
            }
        }
        lastTick = nanos;
    }

    private void startFrame() {
        behind = false;
        gaps = 0;
        gapSum = 0L;
    }

    private void onEdge(long nanos) {
        if (lastEdge == Stamps.NEVER || nanos - lastEdge > EDGES_NANOS) {
            edgeCount = 0;
        }
        lastEdge = nanos;
        int slot = edgeCount++ & EDGES - 1;
        apart[slot] = gapSum / gaps;
        drawn[slot] = nanos - lastTick - apart[slot];
    }

    /**
     * The answer that just arrived was held. True if the frame before it ran several ticks: on a slow computer
     * ({@link #full}) the answer waited for them.
     */
    boolean onHeld() {
        boolean several = behind;
        behind = false;
        released = gaps > 0;
        turnedWhileHeld = turnedLater || turnedWhileHeld && !several;
        return several;
    }

    /** The view turned in a later tick that the last held answer waited for: another frame began without an answer. */
    boolean turned() {
        return turnedWhileHeld;
    }

    /**
     * True if the client's ticks take most of the time they have, so its frames run several of them. An answer comes
     * between two frames only, and it waits for all the ticks of one. These come right behind each other, and between the
     * last of one frame and the first of the next the computer also draws. On a quick computer whose answers are held, a
     * tick comes no later after the one before it because an answer came between them, and none comes before it is due. The
     * client reads its mouse once a frame, so its view turns in a frame's first tick only.
     */
    boolean full() {
        return !turnedWhileHeld && edgeCount >= MIN_EDGES
                && (average(drawn) >= DRAW_NANOS || average(apart) < DUE_NANOS);
    }

    /** True if they show no such frames, and neither does the last one, which may be the first of a fight. */
    boolean quick() {
        return !turnedWhileHeld && edgeCount >= MIN_EDGES && !full() && drawn[edgeCount - 1 & EDGES - 1] < DRAW_NANOS;
    }

    private long average(long[] values) {
        int n = Math.min(edgeCount, EDGES);
        long sum = 0L;
        for (int i = 0; i < n; i++) {
            sum += values[i];
        }
        return sum / n;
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
