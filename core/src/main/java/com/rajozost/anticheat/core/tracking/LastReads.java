package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * What a reader last found in the cells near the player, for a cell's state before a change: one per slot, so a cell
 * far from the last ones may take a near one's.
 */
final class LastReads {

    private static final int SLOTS = 512;

    private final long[] key = new long[SLOTS];
    private final int[] state = new int[SLOTS];
    /** What the client had answered then. */
    private final long[] answered = new long[SLOTS];

    LastReads() {
        clear();
    }

    void clear() {
        Arrays.fill(key, Long.MIN_VALUE);
    }

    void put(int x, int y, int z, long key, int state, long answered) {
        int slot = slot(x, y, z);
        this.key[slot] = key;
        this.state[slot] = state;
        this.answered[slot] = answered;
    }

    /**
     * As {@link #put} for a reader that found {@code state} in a cell nothing was sent of since its chunk's data: one
     * farther behind than the last finds the same.
     */
    void found(int x, int y, int z, long key, int state, long answered, long chunkSince) {
        int slot = slot(x, y, z);
        boolean same = this.key[slot] == key && this.state[slot] == state && this.answered[slot] > chunkSince;
        put(x, y, z, key, state, same ? Math.min(this.answered[slot], answered) : answered);
    }

    /** Where the cell is kept, or -1. */
    int find(int x, int y, int z, long key) {
        int slot = slot(x, y, z);
        return this.key[slot] == key ? slot : -1;
    }

    int state(int slot) {
        return state[slot];
    }

    long answered(int slot) {
        return answered[slot];
    }

    private static int slot(int x, int y, int z) {
        return (y & 7) << 6 | (z & 7) << 3 | x & 7;
    }
}
