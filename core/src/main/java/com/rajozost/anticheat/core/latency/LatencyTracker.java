package com.rajozost.anticheat.core.latency;

/**
 * Tracks the anti-cheat's own transaction pings ({@code S32}/{@code C0F}, window 0, negative action ids) and
 * keep-alives for one connection.
 *
 * <p>Every own transaction gets a monotonically increasing sequence number when it is written. Because the vanilla
 * client answers transactions in order, on the same TCP stream as everything else, {@link #ackedSequence()} tells
 * exactly which prefix of the outbound stream the client has processed: every packet written before transaction
 * {@code n} has been processed once {@code n} is acknowledged, and nothing written after transaction {@code n} has
 * been processed while {@code n} is not.
 *
 * <p>Answers that skip a pending transaction, repeat one, or acknowledge one that was never sent are counted as
 * protocol anomalies (a vanilla client cannot produce them); they are facts for checks, not verdicts.
 */
public final class LatencyTracker {

    private static final int PENDING_CAPACITY = 1024;
    /** {@link #onTransactionAck} result for an answer that matches no pending transaction. */
    public static final int UNKNOWN_ANSWER = -1;
    private static final int RTT_WINDOW = 64;

    private final short[] pendingIds = new short[PENDING_CAPACITY];
    private final long[] pendingSeqs = new long[PENDING_CAPACITY];
    private final long[] pendingNanos = new long[PENDING_CAPACITY];
    private int pendingHead;
    private int pendingSize;

    /** Volatile: read by the main thread (PredictionA's Depth Strider window). */
    private volatile long sentSequence;
    private long ackedSequence;
    private long lastAckNanos;

    private final long[] rttWindow = new long[RTT_WINDOW];
    private int rttCount;
    /** Round trips recorded so far; the median cache is valid while it still equals {@link #medianStamp}. */
    private long rttSamples;
    private long medianStamp = -1;
    private long medianCache = -1;
    /** The window's round trips in ascending order, kept on each answer (O(64) shift) instead of sorted per ask. */
    private final long[] rttSorted = new long[RTT_WINDOW];
    private int rttIndex;
    private long lastRttNanos = -1;

    private long anomalyCount;
    private boolean overflowed;

    /**
     * The server writes one own transaction every tick (main thread), and the send time is taken on the connection's
     * network thread as it encodes it. A gap of {@value #PAUSE_MIN_MS} ms or more between two of them means the
     * server itself stood still: the tick loop, the network thread, the whole JVM (GC) or the machine (swap, CPU
     * steal). Everything the client sent meanwhile is read late, all at once. The gap minus one tick is a pause.
     */
    public static final long PAUSE_MIN_MS = 150L;
    private static final long PAUSE_MIN_NANOS = PAUSE_MIN_MS * 1_000_000L;
    private static final long TICK_NANOS = 50_000_000L;
    private static final int PAUSE_CAPACITY = 16;
    private final long[] pauseStart = new long[PAUSE_CAPACITY];
    private final long[] pauseEnd = new long[PAUSE_CAPACITY];
    private int pauseNext;
    private int pauseCount;
    private long lastSentNanos = Long.MIN_VALUE;

    // Connection quality for the cheat rating (display and weighting only, never a verdict). O(1) per answer.
    /** A round trip this far above the smoothed one (at least) is a lag spike: a stall, a retransmit or a burst. */
    static final long SPIKE_MIN_NANOS = 75_000_000L;
    /** Answers within this of the previous spike belong to the same spike (a stall answers many at once). */
    static final long SPIKE_EPISODE_NANOS = 1_000_000_000L;
    /** {@link #recentSpikes} halves every minute. */
    static final double SPIKE_HALF_LIFE_NANOS = 60e9;
    private long smoothedRtt = -1;
    private long jitter;
    private double spikeScore;
    private long spikeScoreNanos;
    private long lastSpikeNanos;
    private boolean spiked;

    // Keep-alives written and not yet answered: the server's own and the anti-cheat's probes, oldest first.
    private static final int KEEPALIVE_CAPACITY = 64;
    /** Later transactions answered (about 2 s of them) before a pending keep-alive counts as ignored. */
    static final int KEEPALIVE_IGNORED_AFTER = 40;
    private final long[] keepAliveIds = new long[KEEPALIVE_CAPACITY];
    private final long[] keepAliveNanos = new long[KEEPALIVE_CAPACITY];
    /** The last own transaction written before each pending keep-alive ({@link #sentSequence()} at its write). */
    private final long[] keepAliveSeqs = new long[KEEPALIVE_CAPACITY];
    /** Judged for {@link #ignoredKeepAlive()}, or exempt: a later one was written before its answer was due. */
    private final boolean[] keepAliveSettled = new boolean[KEEPALIVE_CAPACITY];
    private int keepAliveHead;
    private int keepAliveSize;
    private long lastKeepAliveRttNanos = -1;
    private long lastKeepAliveSequence = -1;
    private boolean keepAliveMatched;
    private boolean keepAliveOverflowed;

    /** True if the transaction is one this tracker owns (window 0, negative id, not yet accepted). */
    public static boolean isOwnTransaction(int windowId, short actionId, boolean accepted) {
        return windowId == 0 && actionId < 0;
    }

    /** Records an own transaction written to the client. Returns its sequence number. */
    public long onTransactionSent(short actionId, long nanos) {
        long seq = ++sentSequence;
        if (lastSentNanos != Long.MIN_VALUE && nanos - lastSentNanos >= PAUSE_MIN_NANOS) {
            pauseStart[pauseNext] = lastSentNanos + TICK_NANOS;
            pauseEnd[pauseNext] = nanos;
            pauseNext = (pauseNext + 1) % PAUSE_CAPACITY;
            pauseCount = Math.min(PAUSE_CAPACITY, pauseCount + 1);
        }
        lastSentNanos = nanos;
        if (pendingSize == PENDING_CAPACITY) {
            // The client has not answered ~50 s of transactions. Treat the oldest as lost; timing is unreliable.
            overflowed = true;
            pendingHead = (pendingHead + 1) % PENDING_CAPACITY;
            pendingSize--;
        }
        int slot = (pendingHead + pendingSize) % PENDING_CAPACITY;
        pendingIds[slot] = actionId;
        pendingSeqs[slot] = seq;
        pendingNanos[slot] = nanos;
        pendingSize++;
        return seq;
    }

    /**
     * How long the server itself stood still between {@code from} and {@code to} (see {@link #PAUSE_MIN_MS}), including
     * a pause still running at {@code to}. O({@value #PAUSE_CAPACITY}), no allocation.
     */
    public long serverPausedNanos(long from, long to) {
        long total = 0L;
        for (int k = 0; k < pauseCount; k++) {
            total += Math.max(0L, Math.min(to, pauseEnd[k]) - Math.max(from, pauseStart[k]));
        }
        if (lastSentNanos != Long.MIN_VALUE && to - lastSentNanos >= PAUSE_MIN_NANOS) {
            total += Math.max(0L, to - Math.max(from, lastSentNanos + TICK_NANOS));
        }
        return total;
    }

    /**
     * Records a client answer to an own transaction. Returns 0 for the answer a vanilla client gives (the oldest
     * pending one), the number of pending transactions it skipped, or {@link #UNKNOWN_ANSWER} for an answer to no
     * pending transaction (never sent, or answered before). Answers before the first match are always 0 (see below).
     */
    public int onTransactionAck(short actionId, long nanos) {
        if (pendingSize == 0) {
            if (ackedSequence != 0) {
                anomalyCount++;
                return UNKNOWN_ANSWER;
            }
            // Before the first matched answer, an unknown answer is for a transaction written before tracking began
            // (a trace started mid-session); live sessions start before any transaction is written.
            return 0;
        }
        int skipped = 0;
        if (pendingIds[pendingHead] != actionId) {
            int skip = -1;
            for (int i = 1; i < pendingSize; i++) {
                if (pendingIds[(pendingHead + i) % PENDING_CAPACITY] == actionId) {
                    skip = i;
                    break;
                }
            }
            if (skip < 0 && ackedSequence == 0) {
                return 0; // written before tracking began, as above
            }
            // Not the oldest pending one: the client skipped or invented a transaction.
            anomalyCount++;
            if (skip < 0) {
                return UNKNOWN_ANSWER;
            }
            pendingHead = (pendingHead + skip) % PENDING_CAPACITY;
            pendingSize -= skip;
            skipped = skip;
        }
        long seq = pendingSeqs[pendingHead];
        long sent = pendingNanos[pendingHead];
        pendingHead = (pendingHead + 1) % PENDING_CAPACITY;
        pendingSize--;
        if (overflowed && pendingSize == 0) {
            // Every transaction kept after the drop is answered in order, so the dropped ones' answers (which came
            // first) are behind: sequence-based reasoning holds again.
            overflowed = false;
        }

        ackedSequence = seq;
        lastAckNanos = nanos;
        lastRttNanos = nanos - sent;
        pushRtt(lastRttNanos);
        updateLink(lastRttNanos, nanos);
        updateFloor(lastRttNanos, nanos);
        return skipped;
    }

    // Floor: the fastest round trip of the last FLOOR_SECONDS, as one minimum per second (O(1) per answer).
    static final int FLOOR_SECONDS = 30;
    private static final long SECOND = 1_000_000_000L;
    private final long[] floorMin = new long[FLOOR_SECONDS];
    private final long[] floorSecond = new long[FLOOR_SECONDS];
    {
        java.util.Arrays.fill(floorSecond, Long.MIN_VALUE);
    }

    private void updateFloor(long rtt, long nanos) {
        long second = Math.floorDiv(nanos, SECOND);
        int slot = (int) Math.floorMod(second, (long) FLOOR_SECONDS);
        if (floorSecond[slot] != second) {
            floorSecond[slot] = second;
            floorMin[slot] = rtt;
        } else if (rtt < floorMin[slot]) {
            floorMin[slot] = rtt;
        }
    }

    /**
     * The fastest transaction round trip answered in the last {@value #FLOOR_SECONDS} s: what the connection can do
     * when nothing holds packets back. -1 without an answer in that time. O(30), no allocation.
     */
    public long floorNanos(long now) {
        long second = Math.floorDiv(now, SECOND);
        long min = -1;
        for (int i = 0; i < FLOOR_SECONDS; i++) {
            long s = floorSecond[i];
            if (s != Long.MIN_VALUE && second - s < FLOOR_SECONDS && second >= s && (min < 0 || floorMin[i] < min)) {
                min = floorMin[i];
            }
        }
        return min;
    }

    /**
     * How far each second's fastest round trip lay above {@code floorNanos} ({@link #floorNanos} at {@code now}), on
     * average over the same {@value #FLOOR_SECONDS} s: how close the floor comes to what the line can do. Under 3 ms on
     * a steady line, 10-20 ms with strong jitter or at a low frame rate. O(30), no allocation.
     */
    public long floorSpreadNanos(long now, long floorNanos) {
        long second = Math.floorDiv(now, SECOND);
        long sum = 0;
        int seconds = 0;
        for (int i = 0; i < FLOOR_SECONDS; i++) {
            long s = floorSecond[i];
            if (s != Long.MIN_VALUE && second - s < FLOOR_SECONDS && second >= s) {
                sum += floorMin[i] - floorNanos;
                seconds++;
            }
        }
        return seconds == 0 ? 0 : sum / seconds;
    }

    /**
     * The last own transaction written at or before {@code cutoffNanos}, counting only unanswered ones; the
     * acknowledged sequence when none of the unanswered ones is that old. Send times grow along the queue, so this is a
     * binary search: O(log pending), no allocation.
     */
    public long sequenceSentBy(long cutoffNanos) {
        if (pendingSize == 0 || pendingNanos[pendingHead] > cutoffNanos) {
            return ackedSequence;
        }
        int lo = 0;
        int hi = pendingSize - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pendingNanos[(pendingHead + mid) % PENDING_CAPACITY] <= cutoffNanos) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return pendingSeqs[(pendingHead + lo) % PENDING_CAPACITY];
    }

    /** RFC 6298-style smoothed round trip and mean deviation, plus lag spike episodes. No allocation. */
    private void updateLink(long rtt, long nanos) {
        if (smoothedRtt < 0) {
            smoothedRtt = rtt;
            jitter = rtt / 2;
            return;
        }
        long base = smoothedRtt;
        if (rtt - base > Math.max(SPIKE_MIN_NANOS, base / 2)) {
            if (!spiked || nanos - lastSpikeNanos > SPIKE_EPISODE_NANOS) {
                spikeScore = recentSpikes(nanos) + 1.0D;
                spikeScoreNanos = nanos;
            }
            spiked = true;
            lastSpikeNanos = nanos;
            // A spike does not move the baseline much: the next calm answers show the real connection again.
            rtt = base + Math.max(SPIKE_MIN_NANOS, base / 2);
        }
        jitter += (Math.abs(rtt - base) - jitter) / 4;
        smoothedRtt = base + (rtt - base) / 8;
    }

    public void onKeepAliveSent(long id, long nanos) {
        if (keepAliveSize == KEEPALIVE_CAPACITY) {
            keepAliveOverflowed = true;
            keepAliveHead = (keepAliveHead + 1) % KEEPALIVE_CAPACITY;
            keepAliveSize--;
        }
        int slot = (keepAliveHead + keepAliveSize) % KEEPALIVE_CAPACITY;
        keepAliveIds[slot] = id;
        keepAliveNanos[slot] = nanos;
        keepAliveSeqs[slot] = sentSequence;
        keepAliveSettled[slot] = false;
        if (keepAliveSize > 0) {
            int before = (slot + KEEPALIVE_CAPACITY - 1) % KEEPALIVE_CAPACITY;
            // Two under way: a proxy that remembers only the last id drops the first one's answer.
            keepAliveSettled[before] |= ackedSequence <= keepAliveSeqs[before];
        }
        keepAliveSize++;
    }

    /**
     * Records a client answer to a keep-alive. Returns its round trip, or -1 if no pending keep-alive has this id.
     * Answers come in order, so older pending ones are dropped (the client skipped them).
     */
    public long onKeepAliveAck(long id, long nanos) {
        for (int i = 0; i < keepAliveSize; i++) {
            int slot = (keepAliveHead + i) % KEEPALIVE_CAPACITY;
            if (keepAliveIds[slot] == id) {
                lastKeepAliveRttNanos = nanos - keepAliveNanos[slot];
                lastKeepAliveSequence = keepAliveSeqs[slot];
                keepAliveMatched = true;
                keepAliveHead = (slot + 1) % KEEPALIVE_CAPACITY;
                keepAliveSize -= i + 1;
                return lastKeepAliveRttNanos;
            }
        }
        return -1;
    }

    /**
     * After a transaction answer: how many transactions written after a pending keep-alive are answered, once that is
     * {@value #KEEPALIVE_IGNORED_AFTER} or more, or 0. The client reads both in order and answers the keep-alive first, so
     * this one is not coming. Each keep-alive counts once, and not when another was written before its answer was due.
     */
    public long ignoredKeepAlive() {
        for (int i = 0; i < keepAliveSize; i++) {
            int slot = (keepAliveHead + i) % KEEPALIVE_CAPACITY;
            long after = ackedSequence - keepAliveSeqs[slot];
            if (after < KEEPALIVE_IGNORED_AFTER) {
                return 0L;
            }
            if (!keepAliveSettled[slot] && keepAliveSeqs[slot] > 0L) {
                keepAliveSettled[slot] = true;
                return after;
            }
        }
        return 0L;
    }

    /** Sequence of the oldest unanswered own transaction, or -1 if none is pending. */
    public long oldestPendingSequence() {
        return pendingSize == 0 ? -1L : pendingSeqs[pendingHead];
    }

    /** Sequence number of the last own transaction written. Safe from any thread. */
    public long sentSequence() {
        return sentSequence;
    }

    /** When the last own transaction was written ({@code Long.MIN_VALUE} before the first). Network thread. */
    public long lastSentNanos() {
        return lastSentNanos;
    }

    /** Sequence number of the last own transaction the client has answered (0 if none). */
    public long ackedSequence() {
        return ackedSequence;
    }

    /** Number of own transactions written but not yet answered. */
    public int pendingCount() {
        return pendingSize;
    }

    /** Nanos since the oldest unanswered own transaction was written, or 0 if none is pending. */
    public long oldestPendingAgeNanos(long now) {
        return pendingSize == 0 ? 0 : now - pendingNanos[pendingHead];
    }

    public long lastRttNanos() {
        return lastRttNanos;
    }

    public long lastKeepAliveRttNanos() {
        return lastKeepAliveRttNanos;
    }

    /**
     * The last own transaction written before the keep-alive answered last, or -1 if none was answered. Keep-alives and
     * transactions travel in one TCP stream and the client handles them in order, so once that keep-alive is answered,
     * no transaction written after it may have been answered before it.
     */
    public long lastKeepAliveSequence() {
        return lastKeepAliveSequence;
    }

    /**
     * True if an unknown keep-alive answer can only be one the client made up: one keep-alive was matched already
     * (earlier ones may predate tracking, e.g. a trace started mid-session) and none was ever dropped unanswered.
     */
    public boolean keepAliveIdsReliable() {
        return keepAliveMatched && !keepAliveOverflowed;
    }

    public long lastAckNanos() {
        return lastAckNanos;
    }

    /**
     * The server time the client had answered when a packet that arrives at {@code now} was sent: when the server wrote the
     * last own transaction answered before it. A packet comes its own delay, the transaction's and up to a tick between
     * them after that, so the time in between falls with the delay. {@code now} before the first answer.
     */
    public long answeredNanos(long now) {
        return ackedSequence == 0 ? now : lastAckNanos - lastRttNanos;
    }

    /**
     * Median of the last {@value #RTT_WINDOW} transaction round trips, or -1 without samples. Every check asks for it
     * with each judgement, read from a window kept sorted as round trips arrive; no allocation. Synchronized only for
     * the rare reader on another thread (diagnostics), which may share the scratch array.
     */
    public synchronized long medianRttNanos() {
        long stamp = rttSamples;
        if (stamp == medianStamp) {
            return medianCache;
        }
        int n = rttCount;
        if (n == 0) {
            return -1;
        }
        medianCache = rttSorted[n / 2];
        medianStamp = stamp;
        return medianCache;
    }

    /** Adds one round trip to the window and to its sorted copy (evicting the oldest when full). */
    private synchronized void pushRtt(long rtt) {
        int n = rttCount;
        if (n == RTT_WINDOW) {
            // Drop the evicted value: any slot holding it will do, equal values are interchangeable.
            int at = java.util.Arrays.binarySearch(rttSorted, 0, n, rttWindow[rttIndex]);
            n--;
            System.arraycopy(rttSorted, at + 1, rttSorted, at, n - at);
        }
        int at = java.util.Arrays.binarySearch(rttSorted, 0, n, rtt);
        if (at < 0) {
            at = -at - 1;
        }
        System.arraycopy(rttSorted, at, rttSorted, at + 1, n - at);
        rttSorted[at] = rtt;
        rttWindow[rttIndex] = rtt;
        rttIndex = (rttIndex + 1) % RTT_WINDOW;
        if (rttCount < RTT_WINDOW) {
            rttCount++;
        }
        rttSamples++;
    }

    /** Fastest of the last {@value #RTT_WINDOW} transaction round trips, or -1 without samples. O(64), no allocation. */
    public long minRecentRttNanos() {
        long min = -1;
        for (int i = 0; i < rttCount; i++) {
            if (min < 0 || rttWindow[i] < min) {
                min = rttWindow[i];
            }
        }
        return min;
    }

    /**
     * How far the fastest quarter of the last {@value #RTT_WINDOW} transaction round trips reaches above the fastest one:
     * the line's own spread at its floor, whatever its spikes do. 0 without samples. O(1).
     */
    public long recentFloorSpreadNanos() {
        return rttCount == 0 ? 0L : rttSorted[rttCount / 4] - rttSorted[0];
    }

    /** Smoothed transaction round trip (spikes clipped), or -1 without samples. */
    public long smoothedRttNanos() {
        return smoothedRtt;
    }

    /** Mean deviation of the round trip (jitter), 0 without samples. */
    public long jitterNanos() {
        return jitter;
    }

    /** Lag spike episodes, halved every minute: about the spikes of the last one to two minutes. */
    public double recentSpikes(long now) {
        if (!spiked || spikeScore == 0.0D) {
            return 0.0D;
        }
        long dt = Math.max(0L, now - spikeScoreNanos);
        return spikeScore * Math.pow(0.5D, dt / SPIKE_HALF_LIFE_NANOS);
    }

    /** True if the last lag spike ended within {@code windowNanos}. */
    public boolean spikedWithin(long now, long windowNanos) {
        return spiked && now - lastSpikeNanos <= windowNanos;
    }

    /**
     * True if an own transaction has waited clearly longer than the connection's usual round trip: the client (or its
     * connection) is not answering right now.
     */
    public boolean stalled(long now) {
        long base = smoothedRtt < 0 ? 0L : smoothedRtt;
        return oldestPendingAgeNanos(now) > base + Math.max(SPIKE_MIN_NANOS * 2, base / 2);
    }

    public long anomalyCount() {
        return anomalyCount;
    }

    /**
     * True if pending transactions had to be dropped and not every transaction kept since then has been answered yet;
     * sequence-based reasoning is unreliable meanwhile.
     */
    public boolean hasOverflowed() {
        return overflowed;
    }
}
