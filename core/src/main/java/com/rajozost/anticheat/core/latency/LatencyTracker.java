package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.util.Stamps;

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
    /** How long after its first answer a client's code still runs for the first time ({@link #warmsUp}). */
    private static final long WARM_UP_NANOS = 10_000_000_000L;
    /** {@link #onTransactionAck} result for an answer that matches no pending transaction. */
    public static final int UNKNOWN_ANSWER = -1;

    private final short[] pendingIds = new short[PENDING_CAPACITY];
    private final long[] pendingSeqs = new long[PENDING_CAPACITY];
    private final long[] pendingNanos = new long[PENDING_CAPACITY];
    private int pendingHead;
    private int pendingSize;

    /** Volatile: read by the main thread (PredictionA's Depth Strider window). */
    private volatile long sentSequence;
    private long warmUpSequence;
    private long firstAckNanos;
    private long ackedSequence;
    private long lastAckNanos;

    private long lastRttNanos = -1;
    private final RoundTripSeconds roundTrips = new RoundTripSeconds();
    private final RecentRtts recent = new RecentRtts();
    private final SmoothedRtt smoothed = new SmoothedRtt();
    private final ServerPauses pauses = new ServerPauses();
    private final KeepAlives keepAlives = new KeepAlives(this);

    private long anomalyCount;
    /** The transaction whose write last dropped an unanswered one: answered, the dropped ones are behind. 0 none. */
    private long overflowSequence;
    private volatile long answerDueNanos = Stamps.NEVER;

    /** True if the transaction is one this tracker owns (window 0, negative id, not yet accepted). */
    public static boolean isOwnTransaction(int windowId, short actionId, boolean accepted) {
        return windowId == 0 && actionId < 0;
    }

    /** Records an own transaction written to the client. Returns its sequence number. */
    public long onTransactionSent(short actionId, long nanos) {
        long seq = ++sentSequence;
        if (warmsUp(nanos)) {
            warmUpSequence = seq;
        }
        pauses.onSent(nanos);
        if (pendingSize == PENDING_CAPACITY) {
            // The client has not answered ~50 s of transactions. Treat the oldest as lost; timing is unreliable.
            overflowSequence = seq;
            pendingHead = (pendingHead + 1) % PENDING_CAPACITY;
            pendingSize--;
        }
        int slot = (pendingHead + pendingSize) % PENDING_CAPACITY;
        pendingIds[slot] = actionId;
        pendingSeqs[slot] = seq;
        pendingNanos[slot] = nanos;
        if (++pendingSize == 1) {
            answerDueNanos = nanos + Math.max(0L, floorNanos(nanos));
        }
        return seq;
    }

    /**
     * When the fastest answer of the last {@value RoundTripSeconds#SECONDS} s would have come for the oldest unanswered
     * own transaction, or {@link Stamps#NEVER} if none is pending. Safe from any thread.
     */
    public long answerDueNanos() {
        return answerDueNanos;
    }

    /**
     * How long the server itself stood still between {@code from} and {@code to} ({@link ServerPauses}), including a pause
     * still running at {@code to}. O(16), no allocation.
     */
    public long serverPausedNanos(long from, long to) {
        return pauses.between(from, to);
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

        if (ackedSequence == 0) {
            firstAckNanos = nanos;
        }
        ackedSequence = seq;
        lastAckNanos = nanos;
        lastRttNanos = nanos - sent;
        recent.add(lastRttNanos);
        smoothed.onAnswer(lastRttNanos, nanos);
        roundTrips.add(lastRttNanos, nanos);
        answerDueNanos = pendingSize == 0 ? Stamps.NEVER : pendingNanos[pendingHead] + floorNanos(nanos);
        return skipped;
    }

    /**
     * The fastest transaction round trip answered in the last {@value RoundTripSeconds#SECONDS} s: what the connection can
     * do when nothing holds packets back. -1 without an answer in that time. O(1), no allocation.
     */
    public long floorNanos(long now) {
        return roundTrips.floorNanos(now);
    }

    /**
     * How far each second's fastest round trip lay above {@code floorNanos} ({@link #floorNanos} at {@code now}), on
     * average over the last {@value RoundTripSeconds#SECONDS} seconds of the clock (the floor also knows the one before):
     * how close the floor comes to what the line can do. Under 3 ms on a steady line, 10-20 ms with strong jitter or at a
     * low frame rate. O(30), no allocation.
     */
    public long floorSpreadNanos(long now, long floorNanos) {
        return roundTrips.floorSpreadNanos(now, floorNanos);
    }

    /**
     * Whether the round trips rose above {@code floorNanos} ({@link #floorNanos} at {@code now}) all at once and stay up:
     * in several of the last seconds not even the fastest answer came on time. A line that jitters, loses segments or
     * pauses still brings some answers in time almost every second; a client that holds what it is sent does not.
     * {@code steady}: only seconds whose answers were about equally late (a slow line that loses segments may bring none in
     * time either). O(30), no allocation.
     */
    public boolean stepped(long now, long floorNanos, boolean steady) {
        return roundTrips.stepped(now, floorNanos, steady);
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

    /** Sequence of the oldest unanswered own transaction, or -1 if none is pending. */
    public long oldestPendingSequence() {
        return pendingSize == 0 ? -1L : pendingSeqs[pendingHead];
    }

    /** Sequence number of the last own transaction written. Safe from any thread. */
    public long sentSequence() {
        return sentSequence;
    }

    /** The first seconds of the client's game, in which anything can take it long. */
    public boolean warmsUp(long nanos) {
        return ackedSequence == 0 || nanos - firstAckNanos < WARM_UP_NANOS;
    }

    /** The last own transaction written while the client {@link #warmsUp}. */
    public long warmUpSequence() {
        return warmUpSequence;
    }

    /** When the last own transaction was written ({@code Long.MIN_VALUE} before the first). Network thread. */
    public long lastSentNanos() {
        return pauses.lastSentNanos();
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

    /** The keep-alives, each placed among the transactions. */
    public KeepAlives keepAlives() {
        return keepAlives;
    }

    /** The usual round trip, its jitter and its lag spikes. */
    public SmoothedRtt smoothed() {
        return smoothed;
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

    /** Median of the last {@value RecentRtts#SIZE} transaction round trips, or -1 without samples. O(1), any thread. */
    public long medianRttNanos() {
        return recent.median();
    }

    /** Fastest of the last {@value RecentRtts#SIZE} transaction round trips, or -1 without samples. O(1). */
    public long minRecentRttNanos() {
        return recent.fastest();
    }

    /**
     * True if an own transaction has waited clearly longer than the connection's usual round trip: the client (or its
     * connection) is not answering right now.
     */
    public boolean stalled(long now) {
        return oldestPendingAgeNanos(now) > smoothed.overdueNanos();
    }

    public long anomalyCount() {
        return anomalyCount;
    }

    /**
     * True if pending transactions had to be dropped and not every transaction kept at the last drop has been answered
     * yet; sequence-based reasoning is unreliable meanwhile. Answers come in order, so after those the dropped ones'
     * are behind. Later transactions do not matter: above one tick of ping some are always pending.
     */
    public boolean hasOverflowed() {
        return ackedSequence < overflowSequence;
    }
}
