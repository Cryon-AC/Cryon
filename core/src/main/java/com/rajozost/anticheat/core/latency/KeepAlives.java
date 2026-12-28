package com.rajozost.anticheat.core.latency;

/**
 * The keep-alives written to the client and not yet answered, the server's own and the anti-cheat's probes, oldest first,
 * each placed among the own transactions. They travel in one TCP stream and the client handles both in order, so either
 * tells what the client had when it answered the other. A 1.19.4+ client whose window was frozen may answer one that
 * comes right after the freeze before those of the freeze, so one that was passed over stays known. Bounded, no
 * allocation. Network thread.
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
    /** Answered ahead of an older one that is still pending. */
    private final boolean[] answered = new boolean[CAPACITY];
    /** The oldest pending one, and how many slots are in use from there on. */
    private int head;
    private int size;
    private long lastRttNanos = -1;
    private long lastSequence = -1;
    private long newestSequence = -1;
    private boolean matched;
    /** The slots in use when one was dropped unanswered that still are: its answer comes before theirs. */
    private int unreliable;

    KeepAlives(LatencyTracker transactions) {
        this.transactions = transactions;
    }

    public void onSent(long id, long nanos) {
        if (size == CAPACITY) {
            dropOldest();
            unreliable = size;
        }
        int slot = (head + size) % CAPACITY;
        ids[slot] = id;
        sentNanos[slot] = nanos;
        sequences[slot] = transactions.sentSequence();
        settled[slot] = false;
        answered[slot] = false;
        if (size > 0) {
            int before = (slot + CAPACITY - 1) % CAPACITY;
            // Two under way: a proxy that remembers only the last id drops the first one's answer.
            settled[before] |= transactions.ackedSequence() <= sequences[before];
        }
        size++;
    }

    /** Lets go of the oldest one, and of those behind it that are answered. */
    private void dropOldest() {
        do {
            head = (head + 1) % CAPACITY;
            size--;
            unreliable = Math.max(0, unreliable - 1);
        } while (size > 0 && answered[head]);
    }

    /** Records a client answer. Returns its round trip, or -1 if no pending keep-alive has this id. */
    public long onAnswer(long id, long nanos) {
        for (int i = 0; i < size; i++) {
            int slot = (head + i) % CAPACITY;
            if (ids[slot] == id && !answered[slot]) {
                lastRttNanos = nanos - sentNanos[slot];
                lastSequence = sequences[slot];
                newestSequence = Math.max(newestSequence, lastSequence);
                matched = true;
                answered[slot] = true;
                if (i == 0) {
                    dropOldest();
                }
                return lastRttNanos;
            }
        }
        return -1;
    }

    /**
     * After a transaction answer: how many transactions written after a pending keep-alive are answered, once that is
     * {@value #IGNORED_AFTER} or more, or 0. The client answers the keep-alive first, so this one is late or not coming.
     * Each counts once, and not when another was written before its answer was due.
     */
    public long ignored() {
        for (int i = 0; i < size; i++) {
            int slot = (head + i) % CAPACITY;
            long after = transactions.ackedSequence() - sequences[slot];
            if (after < IGNORED_AFTER) {
                return 0L;
            }
            if (!settled[slot] && !answered[slot] && sequences[slot] > 0L) {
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

    /** The last own transaction written before the newest keep-alive answered, or -1: the client has read it. */
    public long newestSequence() {
        return newestSequence;
    }

    /**
     * True if an unknown answer can only be one the client made up: one keep-alive was matched already (earlier ones may
     * predate tracking, e.g. a trace started mid-session) and none was dropped here whose answer may still come.
     */
    public boolean idsReliable() {
        return matched && unreliable == 0;
    }
}
