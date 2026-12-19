package com.rajozost.anticheat.core.util;

import java.util.Arrays;

/**
 * Open-addressing {@code long -> int} map without boxing (linear probing, at most half full). Single-threaded. Key 0
 * marks a free slot in the table and is kept on the side.
 */
public final class LongIntMap {

    private static final int MIN_CAPACITY = 16;

    private long[] keys;
    private int[] values;
    private int size;
    private boolean hasZero;
    private int zeroValue;

    public LongIntMap() {
        keys = new long[MIN_CAPACITY];
        values = new int[MIN_CAPACITY];
    }

    public int size() {
        return size;
    }

    /** The value of {@code key}, or {@code missing}. */
    public int get(long key, int missing) {
        if (key == 0L) {
            return hasZero ? zeroValue : missing;
        }
        long[] k = keys;
        int mask = k.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            long at = k[i];
            if (at == key) {
                return values[i];
            }
            if (at == 0L) {
                return missing;
            }
        }
    }

    /** Sets {@code key} to {@code value}; returns the value it had, or {@code missing} if it had none. */
    public int put(long key, int value, int missing) {
        if (key == 0L) {
            int old = hasZero ? zeroValue : missing;
            if (!hasZero) {
                hasZero = true;
                size++;
            }
            zeroValue = value;
            return old;
        }
        long[] k = keys;
        int mask = k.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            long at = k[i];
            if (at == key) {
                int old = values[i];
                values[i] = value;
                return old;
            }
            if (at == 0L) {
                k[i] = key;
                values[i] = value;
                if (++size * 2 > k.length) {
                    grow();
                }
                return missing;
            }
        }
    }

    /** Empties the map and gives a grown table back. */
    public void clear() {
        if (keys.length > MIN_CAPACITY) {
            keys = new long[MIN_CAPACITY];
            values = new int[MIN_CAPACITY];
        } else {
            Arrays.fill(keys, 0L);
        }
        size = 0;
        hasZero = false;
    }

    private void grow() {
        long[] oldKeys = keys;
        int[] oldValues = values;
        long[] k = new long[oldKeys.length * 2];
        int[] v = new int[k.length];
        int mask = k.length - 1;
        for (int j = 0; j < oldKeys.length; j++) {
            long key = oldKeys[j];
            if (key != 0L) {
                int i = mix(key) & mask;
                while (k[i] != 0L) {
                    i = (i + 1) & mask;
                }
                k[i] = key;
                v[i] = oldValues[j];
            }
        }
        keys = k;
        values = v;
    }

    private static int mix(long key) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h ^ (h >>> 32));
    }
}
