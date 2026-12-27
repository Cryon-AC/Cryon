package com.rajozost.anticheat.core.latency;

/**
 * The keep-alives written to the client and not yet answered, the server's own and the anti-cheat's probes, oldest first,
 * each placed among the own transactions. They travel in one TCP stream and the client handles both in order, so either
 * tells what the client had when it answered the other. Bounded, no allocation. Network thread.
 */
public final class KeepAlives {

    private static final int CAPACITY = 64;
    /** Later transactions answered (about 2 s of them) before a pending keep-alive counts as ignored. */
    static final int IGNORED_AFTER = 40;

    private final LatencyTracker transactions;
    private final long[] ids = new long[CAPACITY];
    private final long[] sentNanos = new long[CAPACITY];
    /** The last own transaction written before each. */
    private final long[] sequences = new long[CAPACITY];
    /** Judged for {@link #ignored}, or exempt: a later one was written before its answer was due. */
    private final boolean[] settled = new boolean[CAPACITY];
    private int head;
    private int size;
    private long lastRttNanos = -1;
    private long lastSequence = -1;
    private boolean matched;
    private boolean overflowed;

    KeepAlives(LatencyTracker transactions) {
        this.transactions = transactions;
    }

    public void onSent(long id, long nanos) {
        if (size == CAPACITY) {
            overflowed = true;
            head = (head + 1) % CAPACITY;
            size--;
        }
        int slot = (head + size) % CAPACITY;
        ids[slot] = id;
        sentNanos[slot] = nanos;
        sequences[slot] = transactions.sentSequence();
        settled[slot] = false;
        if (size > 0) {
            int before = (slot + CAPACITY - 1) % CAPACITY;
            // Two under way: a proxy that remembers only the last id drops the first one's answer.
            settled[before] |= transactions.ackedSequence() <= sequences[before];
        }
        size++;
    }

    /**
     * Records a client answer. Returns its round trip, or -1 if no pending keep-alive has this id. Answers come in order,
     * so older pending ones are dropped (the client skipped them).
     */
    public long onAnswer(long id, long nanos) {
        for (int i = 0; i < size; i++) {
            int slot = (head + i) % CAPACITY;
            if (ids[slot] == id) {
                lastRttNanos = nanos - sentNanos[slot];
                lastSequence = sequences[slot];
                matched = true;
                head = (slot + 1) % CAPACITY;
                size -= i + 1;
                return lastRttNanos;
            }
        }
        return -1;
    }

    /**
     * After a transaction answer: how many transactions written after a pending keep-alive are answered, once that is
     * {@value #IGNORED_AFTER} or more, or 0. The client answers the keep-alive first, so this one is not coming. Each
     * counts once, and not when another was written before its answer was due.
     */
    public long ignored() {
        for (int i = 0; i < size; i++) {
            int slot = (head + i) % CAPACITY;
            long after = transactions.ackedSequence() - sequences[slot];
            if (after < IGNORED_AFTER) {
                return 0L;
            }
            if (!settled[slot] && sequences[slot] > 0L) {
                settled[slot] = true;
                return after;
            }
        }
        return 0L;
    }

    /** Round trip of the one answered last, or -1. */
    public long lastRttNanos() {
        return lastRttNanos;
    }

    /**
     * The last own transaction written before the keep-alive answered last, or -1 if none was answered. No transaction
     * written after it may have been answered before that keep-alive.
     */
    public long lastSequence() {
        return lastSequence;
    }

    /**
     * True if an unknown answer can only be one the client made up: one keep-alive was matched already (earlier ones may
     * predate tracking, e.g. a trace started mid-session) and none was ever dropped unanswered.
     */
    public boolean idsReliable() {
        return matched && !overflowed;
    }
}
