package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.latency.LatencyTracker;

import java.util.Arrays;

/**
 * PingSpoofG's measurement: the fastest transaction answer of the last {@value #SECONDS} s minus the fastest keep-alive
 * answer of the same seconds, every {@value #STEP_SECONDS} s. The 1.8.9 client answers a keep-alive on its network
 * thread the moment it reads it, and a transaction at the start of its next frame: of hundreds of answers some arrive
 * just before a frame, so the fastest of each kind is the same round trip (legit traces: at most 3.7 ms apart, also on
 * Clumsy lag and loss). A client that delays only its transaction answers raises the floor every lag check and the hit
 * window use (a free backtrack that also switches the floor-gated checks off above 80 ms) while its keep-alive ping
 * stays.
 *
 * <p>A client whose frames are capped to a steady rate (an unfocused FPS limit while tabbed out) is locked to the
 * server's ticks: every transaction arrives at the same point of a frame and waits the same, up to one frame. It can
 * never wait longer than one server tick, though: a transaction still waiting when the next one arrives is answered in
 * the same frame as it. So without proof of a skipped frame the gap may reach the margin plus {@link #frameNanos}. The
 * proof: a keep-alive answered while a transaction written before it waits (it overtook it), then a tick that is neither
 * close to that answer nor to the flying packet before it, then the transaction's answer. That tick ran in a frame that
 * started after the transaction had arrived, and a vanilla frame answers what has arrived before its ticks.
 *
 * <p>Network thread. O(1) per packet, O({@value #SECONDS}) per comparison, no allocation.
 */
final class AnswerGap {

    static final int SECONDS = 30;
    static final int STEP_SECONDS = 5;
    static final int MIN_TRANSACTIONS = 200;
    static final int MIN_KEEPALIVE_SECONDS = 5;
    /**
     * What a frame-locked client can wait at most, on top of the margin, unless frames were proven skipped: one server
     * tick (a transaction that waits longer is answered in the same frame as the next one).
     */
    static final long FRAME_BOUND_NANOS = 50_000_000L;
    /** A skipped frame is a tick this long after the overtaking keep-alive's answer... */
    static final long SKIP_AFTER_NANOS = 20_000_000L;
    /** ...and this long after the flying packet before it (not the tail of the frame running when it arrived). */
    static final long SKIP_GAP_NANOS = 30_000_000L;
    /** Overtakes with a skipped frame needed in the window, and their share of all overtakes. */
    static final int MIN_SKIPS = 3;
    static final double SKIP_SHARE = 0.1D;
    /** A tick at most this long after an answer shows the client was ticking (one tick, plus jitter). */
    static final long TICKING_NANOS = 100_000_000L;
    private static final long SECOND = 1_000_000_000L;

    // Per second (ring of SECONDS): the fastest transaction and keep-alive answer and the counts.
    private final long[] seconds = new long[SECONDS];
    private final long[] transactionMin = new long[SECONDS];
    private final int[] transactionCount = new int[SECONDS];
    private final long[] keepAliveMin = new long[SECONDS];
    private final int[] overtakes = new int[SECONDS];
    private final int[] skips = new int[SECONDS];
    /** The transaction a keep-alive answer overtook (-1: none), when, and whether a frame was skipped. */
    private long overtaken = -1L;
    private long overtakenAt;
    private boolean overtakenSkipped;
    /**
     * A client that skips idle ticks: the answer that closed an overtake without a skipped frame, until the next tick
     * shows whether the client was ticking (counted) or idle (not judgeable); {@code Long.MIN_VALUE} if none.
     */
    private long closedAt = Long.MIN_VALUE;
    private long lastTick = Long.MIN_VALUE;
    private long lastCompared = Long.MIN_VALUE;
    /** The last second scanned (the minimums may not be met yet; one scan a second at most). */
    private long lastScan = Long.MIN_VALUE;
    /** The second of the last failure ({@link #failed}). */
    private long lastFailed = Long.MIN_VALUE;

    // The last comparison.
    private long fastestTransaction;
    private long fastestKeepAlive;
    private long newestKeepAlive;
    private int transactions;
    private int windowOvertakes;
    private int windowSkips;
    private long compared;
    private long maxNanos = Long.MIN_VALUE;

    AnswerGap() {
        Arrays.fill(seconds, Long.MIN_VALUE);
    }

    /** The ring slot of {@code nanos}, cleared when it held an older second. */
    private int slot(long nanos) {
        long second = Math.floorDiv(nanos, SECOND);
        int slot = (int) Math.floorMod(second, (long) SECONDS);
        if (seconds[slot] != second) {
            seconds[slot] = second;
            transactionMin[slot] = Long.MAX_VALUE;
            transactionCount[slot] = 0;
            keepAliveMin[slot] = Long.MAX_VALUE;
            overtakes[slot] = 0;
            skips[slot] = 0;
        }
        return slot;
    }

    void onKeepAlive(LatencyTracker latency, long rttNanos, long nanos) {
        if (rttNanos > 0) {
            int slot = slot(nanos);
            keepAliveMin[slot] = Math.min(keepAliveMin[slot], rttNanos);
        }
        long before = latency.keepAlives().lastSequence();
        if (overtaken < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            overtaken = before;
            overtakenAt = nanos;
            overtakenSkipped = false;
        }
    }

    void onTick(long nanos) {
        if (closedAt != Long.MIN_VALUE) {
            if (nanos - closedAt <= TICKING_NANOS) {
                overtakes[slot(closedAt)]++;
            }
            closedAt = Long.MIN_VALUE;
        }
        if (overtaken >= 0 && nanos - overtakenAt > SKIP_AFTER_NANOS
                && (lastTick == Long.MIN_VALUE || nanos - lastTick > SKIP_GAP_NANOS)) {
            overtakenSkipped = true;
        }
        lastTick = nanos;
    }

    /** True if a comparison was due and there were enough answers: {@link #nanos} and the rest tell of it. */
    boolean onTransaction(long sequence, long rttNanos, long nanos, boolean skipsTicks) {
        if (overtaken >= 0 && sequence >= overtaken) {
            closeOvertake(nanos, skipsTicks);
            overtaken = -1L;
        }
        if (rttNanos <= 0) {
            return false;
        }
        int slot = slot(nanos);
        transactionMin[slot] = Math.min(transactionMin[slot], rttNanos);
        transactionCount[slot]++;
        long second = seconds[slot];
        if (second == lastScan || lastCompared != Long.MIN_VALUE && second - lastCompared < STEP_SECONDS) {
            return false;
        }
        lastScan = second;
        return compare(second);
    }

    private void closeOvertake(long nanos, boolean skipsTicks) {
        if (overtakenSkipped || !skipsTicks) {
            int slot = slot(nanos);
            overtakes[slot]++;
            if (overtakenSkipped) {
                skips[slot]++;
            }
        } else if (lastTick != Long.MIN_VALUE && overtakenAt - lastTick <= TICKING_NANOS) {
            // A client that skips idle ticks may have run frames without a tick before this answer: the overtake
            // counts only if it was ticking around it (a tick just before the keep-alive's answer and one right
            // after this one), so that a held answer would have shown.
            closedAt = nanos;
        }
    }

    private boolean compare(long second) {
        long transaction = Long.MAX_VALUE;
        long keepAlive = Long.MAX_VALUE;
        long newest = Long.MAX_VALUE;
        int count = 0;
        int keepAliveSeconds = 0;
        int overtaking = 0;
        int skipped = 0;
        for (int i = 0; i < SECONDS; i++) {
            long at = seconds[i];
            if (at == Long.MIN_VALUE || at > second || second - at >= SECONDS) {
                continue;
            }
            count += transactionCount[i];
            overtaking += overtakes[i];
            skipped += skips[i];
            transaction = Math.min(transaction, transactionMin[i]);
            if (keepAliveMin[i] != Long.MAX_VALUE) {
                keepAliveSeconds++;
                keepAlive = Math.min(keepAlive, keepAliveMin[i]);
                if (at > lastFailed) {
                    newest = Math.min(newest, keepAliveMin[i]);
                }
            }
        }
        if (count < MIN_TRANSACTIONS || keepAliveSeconds < MIN_KEEPALIVE_SECONDS) {
            return false;
        }
        lastCompared = second;
        compared++;
        fastestTransaction = transaction;
        fastestKeepAlive = keepAlive;
        newestKeepAlive = newest;
        transactions = count;
        windowOvertakes = overtaking;
        windowSkips = skipped;
        maxNanos = Math.max(maxNanos, nanos());
        return true;
    }

    /** The fastest transaction answer minus the fastest keep-alive answer. */
    long nanos() {
        return fastestTransaction - fastestKeepAlive;
    }

    /**
     * {@link #nanos} by the keep-alives answered since the last failure only, {@code Long.MIN_VALUE} without any. On a
     * line that swings a lot one keep-alive now and then is much faster than every transaction of the window; it stays
     * the fastest for {@value #SECONDS} s, but proves a held answer once.
     */
    long newestNanos() {
        return newestKeepAlive == Long.MAX_VALUE ? Long.MIN_VALUE : fastestTransaction - newestKeepAlive;
    }

    /** The last comparison was a failure: the next one needs a keep-alive of its own. */
    void failed() {
        lastFailed = lastCompared;
    }

    /** What a frame-locked client may wait: a server tick, or the window's mean spacing on a slower server. */
    long frameNanos() {
        return framesSkipped() ? 0L : Math.max(FRAME_BOUND_NANOS, SECONDS * SECOND / transactions);
    }

    private boolean framesSkipped() {
        return windowSkips >= MIN_SKIPS && windowSkips >= SKIP_SHARE * windowOvertakes;
    }

    /** Comparisons so far. */
    long compared() {
        return compared;
    }

    /** The largest gap so far, or {@code Long.MIN_VALUE}. */
    long maxNanos() {
        return maxNanos;
    }

    /** Keep-alive answers that overtook a transaction in the window, and those with a frame proven skipped. */
    int overtakes() {
        return windowOvertakes;
    }

    int skips() {
        return windowSkips;
    }

    /** What an alert says of the last comparison. */
    @Override
    public String toString() {
        return String.format("fastest of %d transaction answers in %d s %.0f ms, fastest keep-alive %.0f ms (+%.0f ms"
                        + " held in the client; %s)", transactions, SECONDS, fastestTransaction / 1e6,
                fastestKeepAlive / 1e6, nanos() / 1e6, framesSkipped()
                        ? String.format("frames skipped in %d of %d overtakes", windowSkips, windowOvertakes)
                        : String.format("over a frame-locked wait of %.0f ms", frameNanos() / 1e6));
    }
}
