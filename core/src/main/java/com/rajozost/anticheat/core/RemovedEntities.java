package com.rajozost.anticheat.core;

/**
 * Players the server removed from this client ({@code S13}), and end crystals on a modern server, with the own
 * transaction written before: once a later
 * one is answered, the client's world has no such entity (entity ids are never reused; a new spawn removes it here).
 */
final class RemovedEntities {

    private static final int CAPACITY = 64;
    private final int[] ids = new int[CAPACITY];
    private final long[] seqs = new long[CAPACITY];
    private int count;

    boolean isEmpty() {
        return count == 0;
    }

    void add(int id, long seq) {
        remove(id);
        if (count == CAPACITY) {
            System.arraycopy(ids, 1, ids, 0, CAPACITY - 1);
            System.arraycopy(seqs, 1, seqs, 0, CAPACITY - 1);
            count--;
        }
        ids[count] = id;
        seqs[count] = seq;
        count++;
    }

    void remove(int id) {
        for (int i = 0; i < count; i++) {
            if (ids[i] == id) {
                System.arraycopy(ids, i + 1, ids, i, count - i - 1);
                System.arraycopy(seqs, i + 1, seqs, i, count - i - 1);
                count--;
                return;
            }
        }
    }

    /** True if the client has certainly removed entity {@code id}, given the acknowledged sequence. */
    boolean certainlyRemoved(int id, long acked) {
        for (int i = 0; i < count; i++) {
            if (ids[i] == id) {
                return acked > seqs[i];
            }
        }
        return false;
    }
}
