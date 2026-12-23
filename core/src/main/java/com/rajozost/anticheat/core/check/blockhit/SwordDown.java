package com.rajozost.anticheat.core.check.blockhit;

import java.util.Arrays;

/**
 * Whether a sword's release reaches the server closer to the next block than the same connection brings its other
 * ticks (BlockHitA's second rule, {@code docs/checks/blockhit.md}).
 *
 * <p>Jitter, lost packets, a stalled line and a stuttering client bring ticks closer together, but none of them knows
 * which ticks have the sword down. An AutoBlock that holds its release back until the next block does: the two arrive
 * together again and again, and the server hardly ever sees the sword down.
 *
 * <p>Such a span, from the packet that let the sword down to the one that put it up {@code k} ticks later, is judged
 * once it lies in the middle of the {@value #KEPT} kept ticks: is it short, and how many of the other spans of {@code k}
 * ticks there are? Short is half a tick or more under {@code k} ticks.
 *
 * <p>One thing on an honest client does know: its own frame. A hit's effects can make the frame after it long, the
 * release is then read late, and the ticks after it are on time again. So every span gets back what its first tick was
 * late, unless an answer to a transaction shows that the client was running meanwhile ({@link #frameLate}).
 *
 * <p>The sum is the logarithm of a bet that a line without knowledge of the sword can only lose in the long run: every
 * span multiplies it by {@code 1 - BET}, plus {@code BET / chance} for a short one, where the chance is the share of
 * short ones among the others. That is 1 at most on average. There are two sums, one for each way to hide the release:
 * <ul>
 * <li>{@link #againstUp}, against the spans that have the sword up at some point: for a client that holds back only the
 * ticks with the sword down.
 * <li>{@link #againstAll}: for a client that sends everything from block to block at once, so that most of its other
 * spans are short too. A small win each time, but every time.
 * </ul>
 * Neither goes below 0, so a hand that starts to cheat late is not ahead. From any one block the chance that a sum gets
 * to {@link #LIMIT} by luck is below e^-20, 1 in 480 million.
 *
 * <p>Network thread. Made with a player's first sword block (7 KB); one pass over the kept ticks per block, and no
 * allocation before the limit.
 */
final class SwordDown {

    /** Ticks kept (12.8 s), and how many of them come after the span that is judged. */
    static final int KEPT = 256;
    static final int AFTER = 128;
    private static final int MASK = KEPT - 1;
    private static final long TICK_NANOS = 50_000_000L;
    /** Longest span judged, in ticks: a hold beyond it is the lag checks' subject. */
    static final int MAX_TICKS = 6;
    /** A span is short when it lost this much of its ticks: half of one. */
    private static final long LOST_NANOS = 25_000_000L;
    /** An answer this soon after a tick came in one burst with it: those are a fraction of a millisecond apart. */
    private static final long BURST_NANOS = 2_000_000L;
    /** An answer this long before a tick is not the start of the tick's own frame: there it takes under 1 ms. */
    private static final long FRAME_NANOS = 10_000_000L;
    /** The most a long frame explains: a client that freezes for longer at every hit is not one to fight with. */
    private static final long MAX_LATE_NANOS = 120_000_000L;
    /** Spans that end closer together than this came out of one stall: one event, only the first counts. */
    private static final long STALL_NANOS = 50_000_000L;
    /** The share of a sum that is bet on every span. */
    private static final double BET = 0.9D;
    /** No span counts as less likely than this, however steady the line: it takes seven short ones in a row. */
    private static final double MIN_CHANCE = 0.05D;
    static final double LIMIT = 20.0D;
    private static final long NONE = -1L;

    private final long[] arrivals = new long[KEPT];
    /** Per tick: how late it was, as far as a long frame of the client can be the reason; 0 for one on time. */
    private final long[] frameLate = new long[KEPT];
    /** Per tick: ticks since the release, up to and with the tick of the next block; 0 everywhere else. */
    private final byte[] sinceRelease = new byte[KEPT];
    /** Per tick with a block that ends a span: the time from the release to it; {@link #NONE} else. */
    private final long[] spanNanos = new long[KEPT];
    private long tick;
    private long lastTick = NONE;
    /** The first answer since the coming tick is overdue. */
    private long overdueAnswer = NONE;

    /** The last release, until the next block: its tick and its arrival. */
    private long releaseTick = NONE;
    private long releaseNanos;
    /** The span that ended since the last tick. */
    private int endedTicks;
    private long endedNanos = NONE;
    private long lastEnd = NONE;

    private double againstUp;
    private double againstAll;
    /** The spans judged since both sums were last 0, their ticks and how long they took. */
    private int spans;
    private int ticks;
    private long nanos;

    SwordDown() {
        Arrays.fill(spanNanos, NONE);
    }

    /** The client answered a transaction. It does so at the start of a frame, before the ticks of that frame. */
    void answer(long now) {
        if (lastTick == NONE) {
            return;
        }
        if (now - lastTick <= BURST_NANOS) {
            // A later frame's answer came in one burst with the tick: it was the way here that was slow, not the frame.
            frameLate[(int) (tick - 1) & MASK] = 0;
        } else if (overdueAnswer == NONE && now - lastTick > TICK_NANOS) {
            overdueAnswer = now;
        }
    }

    /** A packet that let the sword down arrived. */
    void released(long now) {
        releaseTick = tick;
        releaseNanos = now;
    }

    /** A packet that put the sword up arrived. */
    void blocked(long now) {
        long k = releaseTick == NONE ? 0 : tick - releaseTick;
        releaseTick = NONE;
        if (k < 1 || k > MAX_TICKS) {
            return;
        }
        endedTicks = (int) k;
        endedNanos = NONE;
        if (lastEnd == NONE || now - lastEnd >= STALL_NANOS) {
            lastEnd = now;
            endedNanos = now - releaseNanos;
        }
    }

    /**
     * A client tick arrived, after everything else the client sent in it. What was seen when a sum is full (both start
     * over), otherwise null.
     */
    String tick(long now) {
        int i = (int) tick & MASK;
        arrivals[i] = now;
        long read = releaseTick == tick ? releaseNanos : now;
        boolean ran = overdueAnswer != NONE && overdueAnswer <= read - FRAME_NANOS;
        frameLate[i] = lastTick == NONE || ran ? 0
                : Math.max(0, Math.min(MAX_LATE_NANOS, now - lastTick - TICK_NANOS));
        lastTick = now;
        overdueAnswer = NONE;
        sinceRelease[i] = 0;
        for (int j = 0; j < endedTicks; j++) {
            sinceRelease[(int) (tick - j) & MASK] = (byte) (endedTicks - j);
        }
        spanNanos[i] = endedTicks > 0 ? endedNanos : NONE;
        endedTicks = 0;
        tick++;
        int middle = (int) (tick - 1 - AFTER) & MASK;
        return tick >= KEPT && spanNanos[middle] != NONE ? judge(middle) : null;
    }

    private String judge(int end) {
        int k = sinceRelease[end];
        long span = spanNanos[end] + frameLate[end - k & MASK];
        long limit = k * TICK_NANOS - LOST_NANOS;
        // The span itself is among the ones it is compared with, and short: with it none is too rare to have a chance.
        int up = 1;
        int upShort = 1;
        int all = 1;
        int allShort = 1;
        for (int j = k; j < KEPT; j++) {
            int to = (int) (tick + j) & MASK; // the oldest kept tick is tick - KEPT
            int from = to - k & MASK;
            int isShort = arrivals[to] - arrivals[from] + frameLate[from] <= limit ? 1 : 0;
            all++;
            allShort += isShort;
            if (sinceRelease[to] < k) {
                up++;
                upShort += isShort;
            }
        }
        if (againstUp == 0.0D && againstAll == 0.0D) {
            spans = 0;
            ticks = 0;
            nanos = 0;
        }
        spans++;
        ticks += k;
        nanos += span;
        againstUp = Math.max(0.0D, againstUp + gain(span <= limit, (double) upShort / up));
        againstAll = Math.max(0.0D, againstAll + gain(span <= limit, (double) allShort / all));
        if (evidence() < LIMIT) {
            return null;
        }
        againstUp = 0.0D;
        againstAll = 0.0D;
        return String.format("%d releases reached the server with the next block: %.1f ticks with the sword down took"
                + " %.0fms", spans, (double) ticks / spans, nanos / 1e6 / spans);
    }

    private static double gain(boolean isShort, double chance) {
        return Math.log(1.0D - BET + (isShort ? BET / Math.max(MIN_CHANCE, chance) : 0.0D));
    }

    /** The larger of the two sums. */
    double evidence() {
        return Math.max(againstUp, againstAll);
    }
}
