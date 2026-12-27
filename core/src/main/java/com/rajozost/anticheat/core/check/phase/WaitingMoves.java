package com.rajozost.anticheat.core.check.phase;

/**
 * Main thread: the moves from the first failure that waits for a later drain on, in order. The reference after them is
 * only a likely one, so the one before them is put back at the end of the drain. No memory until a move failed.
 */
final class WaitingMoves {
    private static final int SIZE = 64;

    private final Reference reference;
    private final Reference before;
    private SentMove[] moves;
    private int size;
    /** In this drain: how many wait again, and whether any does. */
    private int kept;
    private boolean waits;

    WaitingMoves(Reference reference, PlayerBox box) {
        this.reference = reference;
        this.before = new Reference(box);
    }

    int size() {
        return size;
    }

    SentMove get(int i) {
        return moves[i];
    }

    void beginDrain() {
        kept = 0;
        waits = false;
    }

    /** True if a move already waits again in this drain: the ones after it must too. */
    boolean waits() {
        return waits;
    }

    /** True if no more fit: the rest stays queued behind the ones that wait. */
    boolean full() {
        return waits && kept == SIZE;
    }

    void add(SentMove move) {
        if (!waits) {
            waits = true;
            before.set(reference);
        }
        if (moves == null) {
            moves = new SentMove[SIZE];
            for (int i = 0; i < SIZE; i++) {
                moves[i] = new SentMove();
            }
        }
        // Never past the move being looked at: those behind it are not read yet.
        moves[kept++].set(move);
    }

    void endDrain() {
        size = kept;
        if (waits) {
            reference.backAt(before);
        }
    }
}
