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
 * the same frame as it. So without proof of a held answer the gap may reach the margin plus {@link #frameNanos}. The
 * proof is the order of packets: a keep-alive answered while a transaction written before it waits (it overtook it), then
 * the answer to an older transaction, then a tick, and only then the transaction's answer. The older one was answered
 * with this one there already, and a vanilla client answers all it has before it runs a tick. A slow computer, whose
 * ticks take most of 50 ms each and come one by one, does the same.
 *
 * <p>A keep-alive answered while the game stood still counts for nothing: the line may have been fast only then, with no
 * transaction answered to show it.
 *
 * <p>Network thread. O(1) per packet, O({@value #SECONDS}) per comparison, no allocation.
 */
final class AnswerGap {

    static final int SECONDS = 30;
    static final int STEP_SECONDS = 5;
    static final int MIN_TRANSACTIONS = 200;
    static final int MIN_KEEPALIVE_SECONDS = 5;
    /**
     * What a frame-locked client can wait at most, on top of the margin, unless answers were proven held: one server
     * tick (a transaction that waits longer is answered in the same frame as the next one).
     */
    static final long FRAME_BOUND_NANOS = 50_000_000L;
    /**
     * The answer to an older transaction proves nothing this soon after the keep-alive's: the game may have been reading
     * its queue as both packets came in. The network thread, which waits for that and answers the keep-alive itself, then
     * writes the keep-alive's answer first and the older transaction's right behind it.
     */
    static final long SAME_WRITE_NANOS = 2_000_000L;
    /** Overtakes with a held answer proven that are needed in the window, and their share of all overtakes. */
    static final int MIN_PROOFS = 3;
    static final double PROOF_SHARE = 0.1D;
    /** Overtakes without a proof that show the answers were not held. */
    static final int ENOUGH_OVERTAKES = 15;
    /**
     * A tick at most this long after an answer shows the client was ticking (one tick, plus jitter), and a keep-alive this
     * long after the game's last packet that the game runs.
     */
    static final long TICKING_NANOS = 100_000_000L;
    private static final long SECOND = 1_000_000_000L;

    // Per second (ring of SECONDS): the fastest transaction and keep-alive answer and the counts.
    private final long[] seconds = new long[SECONDS];
    private final long[] transactionMin = new long[SECONDS];
    private final int[] transactionCount = new int[SECONDS];
    private final long[] keepAliveMin = new long[SECONDS];
    private final int[] overtakes = new int[SECONDS];
    private final int[] held = new int[SECONDS];
    /**
     * The transaction a keep-alive answer overtook (-1: none), when, whether an older one was answered since, and whether
     * a tick came after that.
     */
    private long overtaken = -1L;
    private long overtakenAt;
    private boolean olderAnswered;
    private boolean overtakenHeld;
    /**
     * A client that skips idle ticks: the answer that closed an overtake without that proof, until the next tick
     * shows whether the client was ticking (counted) or idle (not judgeable); {@code Long.MIN_VALUE} if none.
     */
    private long closedAt = Long.MIN_VALUE;
    private long lastTick = Long.MIN_VALUE;
    /** The last packet the game itself wrote, a tick's or an answer. */
    private long lastGame = Long.MIN_VALUE;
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
    private int windowHeld;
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
            held[slot] = 0;
        }
        return slot;
    }

    void onKeepAlive(LatencyTracker latency, long rttNanos, long nanos) {
        if (rttNanos > 0 && lastGame != Long.MIN_VALUE && nanos - lastGame <= TICKING_NANOS) {
            int slot = slot(nanos);
            keepAliveMin[slot] = Math.min(keepAliveMin[slot], rttNanos);
        }
        long before = latency.keepAlives().lastSequence();
        if (overtaken < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            overtaken = before;
            overtakenAt = nanos;
            olderAnswered = false;
            overtakenHeld = false;
        }
    }

    void onTick(long nanos) {
        if (closedAt != Long.MIN_VALUE) {
            if (nanos - closedAt <= TICKING_NANOS) {
                overtakes[slot(closedAt)]++;
            }
            closedAt = Long.MIN_VALUE;
        }
        overtakenHeld |= overtaken >= 0 && olderAnswered;
        lastTick = nanos;
        lastGame = nanos;
    }

    /** True if a comparison was due and there were enough answers: {@link #nanos} and the rest tell of it. */
    boolean onTransaction(long sequence, long rttNanos, long nanos, boolean skipsTicks) {
        lastGame = nanos;
        if (overtaken >= 0 && sequence >= overtaken) {
            closeOvertake(nanos, skipsTicks);
            overtaken = -1L;
        }
        olderAnswered |= overtaken >= 0 && nanos - overtakenAt > SAME_WRITE_NANOS;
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
        if (overtakenHeld || !skipsTicks) {
            int slot = slot(nanos);
            overtakes[slot]++;
            if (overtakenHeld) {
                held[slot]++;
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
        int proven = 0;
        for (int i = 0; i < SECONDS; i++) {
            long at = seconds[i];
            if (at == Long.MIN_VALUE || at > second || second - at >= SECONDS) {
                continue;
            }
            count += transactionCount[i];
            overtaking += overtakes[i];
            proven += held[i];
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
        windowHeld = proven;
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
        return answersHeld() ? 0L : Math.max(FRAME_BOUND_NANOS, SECONDS * SECOND / transactions);
    }

    /**
     * Enough keep-alives overtook a transaction to prove held answers, and they did not: an answer held for more than a
     * tick shows in nearly all of them. The line changed instead, and the fastest keep-alive found it empty.
     */
    boolean disproved() {
        return windowOvertakes >= ENOUGH_OVERTAKES && !answersHeld();
    }

    private boolean answersHeld() {
        return windowHeld >= MIN_PROOFS && windowHeld >= PROOF_SHARE * windowOvertakes;
    }

    /** Comparisons so far. */
    long compared() {
        return compared;
    }

    /** The largest gap so far, or {@code Long.MIN_VALUE}. */
    long maxNanos() {
        return maxNanos;
    }

    /** Keep-alive answers that overtook a transaction in the window, and those with the answer proven held. */
    int overtakes() {
        return windowOvertakes;
    }

    int held() {
        return windowHeld;
    }

    /** What an alert says of the last comparison. */
    @Override
    public String toString() {
        return String.format("fastest of %d transaction answers in %d s %.0f ms, fastest keep-alive %.0f ms (+%.0f ms"
                        + " held in the client; %s)", transactions, SECONDS, fastestTransaction / 1e6,
                fastestKeepAlive / 1e6, nanos() / 1e6, answersHeld()
                        ? String.format("held past an older answer and a tick in %d of %d overtakes", windowHeld,
                                windowOvertakes)
                        : String.format("over a frame-locked wait of %.0f ms", frameNanos() / 1e6));
    }
}
