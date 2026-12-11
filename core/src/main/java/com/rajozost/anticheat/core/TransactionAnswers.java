package com.rajozost.anticheat.core;

/**
 * Server transactions ({@code S32}) the client may still answer that are not pending pings: the anti-cheat's own
 * canaries (window 0, own id, accepted = true), which a vanilla client never answers, and the server's rejected window
 * clicks (accepted = false), which it answers once. Single writer: the connection's network thread.
 */
final class TransactionAnswers {

    // Own canaries the client may still be processing: id and the sequence written before each. The client processes
    // them in order, so once a later own transaction is acknowledged a canary can no longer be answered by a client
    // that read it.
    private static final int CANARY_CAPACITY = 8;
    private final short[] canaryIds = new short[CANARY_CAPACITY];
    private final long[] canarySeqs = new long[CANARY_CAPACITY];
    private int canaryCount;
    private long canariesSent;
    // The server's own S32 with accepted = false (a rejected window click) the client may still answer.
    private static final int ASKED_CAPACITY = 16;
    private final int[] askedWindows = new int[ASKED_CAPACITY];
    private final short[] askedIds = new short[ASKED_CAPACITY];
    private final long[] askedSeqs = new long[ASKED_CAPACITY];
    private int askedCount;
    private boolean askedOverflowed;
    private long foreignAnswers;

    /** An own canary written after transaction {@code seq}. */
    void canarySent(short id, long seq) {
        if (canaryCount == CANARY_CAPACITY) {
            System.arraycopy(canaryIds, 1, canaryIds, 0, CANARY_CAPACITY - 1);
            System.arraycopy(canarySeqs, 1, canarySeqs, 0, CANARY_CAPACITY - 1);
            canaryCount--;
        }
        canaryIds[canaryCount] = id;
        canarySeqs[canaryCount] = seq;
        canaryCount++;
        canariesSent++;
    }

    /** A rejected-click {@code S32} written after transaction {@code seq}. */
    void askedSent(int windowId, short id, long seq, long acked) {
        if (askedCount == ASKED_CAPACITY) {
            takeAsked(Integer.MIN_VALUE, (short) 0, acked);
            if (askedCount == ASKED_CAPACITY) {
                // Sixteen rejected clicks unanswered within one round trip: stop judging unasked answers.
                askedOverflowed = true;
                return;
            }
        }
        askedWindows[askedCount] = windowId;
        askedIds[askedCount] = id;
        askedSeqs[askedCount] = seq;
        askedCount++;
    }

    /** Removes canaries the client has certainly read past; returns true (and removes it) if {@code id} is one. */
    boolean takeCanary(short id, long acked) {
        int n = 0;
        boolean found = false;
        for (int i = 0; i < canaryCount; i++) {
            if (!found && canaryIds[i] == id) {
                found = true;
                continue;
            }
            if (canarySeqs[i] < acked) {
                continue;
            }
            canaryIds[n] = canaryIds[i];
            canarySeqs[n] = canarySeqs[i];
            n++;
        }
        canaryCount = n;
        return found;
    }

    /** Matches an answer to a pending rejected-click {@code S32}; drops the ones the client has read past. */
    boolean takeAsked(int windowId, short id, long acked) {
        int n = 0;
        boolean found = false;
        for (int i = 0; i < askedCount; i++) {
            if (!found && askedWindows[i] == windowId && askedIds[i] == id) {
                found = true;
                continue;
            }
            if (askedSeqs[i] < acked) {
                continue;
            }
            askedWindows[n] = askedWindows[i];
            askedIds[n] = askedIds[i];
            askedSeqs[n] = askedSeqs[i];
            n++;
        }
        askedCount = n;
        return found;
    }

    /** Counts an answer to a transaction that is not the anti-cheat's own. */
    void foreignAnswer() {
        foreignAnswers++;
    }

    boolean askedOverflowed() {
        return askedOverflowed;
    }

    long canariesSent() {
        return canariesSent;
    }

    long foreignAnswers() {
        return foreignAnswers;
    }
}
