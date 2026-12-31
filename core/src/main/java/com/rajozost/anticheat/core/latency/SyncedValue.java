package com.rajozost.anticheat.core.latency;

/**
 * A number the server tells the client in packets (an attribute): every value the client may be using, given the
 * transactions it has answered. Network thread. Bounded, no allocation after construction.
 */
public final class SyncedValue {

    /** Changes that may be on their way at once; more are folded into the applied values. */
    static final int CAPACITY = 8;

    private final double[] pending = new double[CAPACITY];
    private final long[] seqs = new long[CAPACITY];
    private int count;
    /** What the client certainly processed last; after an overflow, the lowest and highest it may be. */
    private double appliedLow;
    private double appliedHigh;
    /** The highest since {@link #mark}. */
    private double marked;

    public SyncedValue(double initial) {
        appliedLow = initial;
        appliedHigh = initial;
        marked = initial;
    }

    /** A packet with {@code value} was written after transaction {@code seqBefore}. */
    public void set(double value, long seqBefore) {
        if (count == CAPACITY) {
            appliedLow = Math.min(appliedLow, pending[0]);
            appliedHigh = Math.max(appliedHigh, pending[0]);
            drop();
        }
        pending[count] = value;
        seqs[count++] = seqBefore;
        marked = Math.max(marked, value);
    }

    /** Applies every change the client has certainly processed. */
    public void onAcked(long ackedSeq) {
        while (count > 0 && seqs[0] < ackedSeq) {
            appliedLow = pending[0];
            appliedHigh = pending[0];
            drop();
        }
    }

    /**
     * The client starts over from {@code initial}, a new player entity's value, and has what it had before again from
     * the next {@link #onAcked} on.
     */
    public void restart(double initial) {
        if (appliedLow == initial && appliedHigh == initial) {
            return;
        }
        marked = Math.max(marked, initial);
        if (appliedLow != appliedHigh || count == CAPACITY) {
            appliedLow = Math.min(appliedLow, initial);
            appliedHigh = Math.max(appliedHigh, initial);
            return;
        }
        for (int i = count++; i > 0; i--) {
            pending[i] = pending[i - 1];
            seqs[i] = seqs[i - 1];
        }
        pending[0] = appliedHigh;
        seqs[0] = -1L;
        appliedLow = initial;
        appliedHigh = initial;
    }

    /** The client set it to {@code value} itself, after every change that one that answered {@code ackedSeq} may have. */
    public void own(double value, long ackedSeq) {
        onAcked(ackedSeq + 1L);
        appliedLow = value;
        appliedHigh = value;
        marked = Math.max(marked, value);
    }

    private void drop() {
        count--;
        for (int i = 0; i < count; i++) {
            pending[i] = pending[i + 1];
            seqs[i] = seqs[i + 1];
        }
    }

    /** The highest value the client may be using. */
    public double high() {
        return high(-1L);
    }

    /**
     * As {@link #high()} for a client that has processed at least every change written before transaction
     * {@code processedSeq} (negative: only what it answered, as {@code GameModeTracker.possiblyAtPick}).
     */
    public double high(long processedSeq) {
        double high = appliedHigh;
        for (int i = 0; i < count; i++) {
            high = seqs[i] < processedSeq ? pending[i] : Math.max(high, pending[i]);
        }
        return high;
    }

    /** From now on {@link #highSinceMark} starts over. */
    public void mark() {
        marked = high();
    }

    /** The highest value the client may have used at any time since {@link #mark}. */
    public double highSinceMark() {
        return marked;
    }

    /** The lowest value the client may be using. */
    public double low() {
        double low = appliedLow;
        for (int i = 0; i < count; i++) {
            low = Math.min(low, pending[i]);
        }
        return low;
    }

    /** Whether {@code value} is one that is not applied, though a client that answered {@code ackedSeq} may have it. */
    public boolean came(double value, long ackedSeq) {
        for (int i = 0; i < count && seqs[i] <= ackedSeq; i++) {
            if (pending[i] == value) {
                return true;
            }
        }
        return false;
    }

    /** What the client that answered {@code ackedSeq} just did shows that it has {@code value}, if that {@link #came}. */
    public void proven(double value, long ackedSeq) {
        for (int i = 0; i < count && seqs[i] <= ackedSeq; i++) {
            if (pending[i] == value) {
                appliedLow = value;
                appliedHigh = value;
                for (; i >= 0; i--) {
                    drop();
                }
                return;
            }
        }
    }

    /** Every value the client may be using, in {@code out} ({@link #MAX_VALUES} long); returns how many. */
    public int values(double[] out) {
        int n = 0;
        out[n++] = appliedLow;
        if (appliedHigh != appliedLow) {
            out[n++] = appliedHigh;
        }
        for (int i = 0; i < count; i++) {
            if (pending[i] != out[n - 1]) {
                out[n++] = pending[i];
            }
        }
        return n;
    }

    /** The most values {@link #values} gives. */
    public static final int MAX_VALUES = CAPACITY + 2;

    /** What the client certainly uses, as long as it is {@link #sure}. */
    public double applied() {
        return appliedHigh;
    }

    /** What the server sent last. */
    public double latest() {
        return count == 0 ? appliedHigh : pending[count - 1];
    }

    /** Whether a client that has answered {@code ackedSeq}, and no more, certainly uses {@link #applied}. */
    public boolean sure(long ackedSeq) {
        for (int i = 0; i < count && seqs[i] <= ackedSeq; i++) {
            if (pending[i] != appliedHigh) {
                return false;
            }
        }
        return appliedLow == appliedHigh;
    }

    /** Whether the client uses {@link #applied}: no other value is on its way, also not one that is taken back. */
    public boolean sure() {
        for (int i = 0; i < count; i++) {
            if (pending[i] != appliedHigh) {
                return false;
            }
        }
        return appliedLow == appliedHigh;
    }
}
