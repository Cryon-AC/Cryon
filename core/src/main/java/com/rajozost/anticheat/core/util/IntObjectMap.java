package com.rajozost.anticheat.core.util;

import java.util.Arrays;

/**
 * Open-addressing {@code int -> V} map without boxing. Single-threaded. Iteration is via {@link #next(int)}, or
 * {@link #capacity()} skipping null values, with {@link #keyAt(int)} and {@link #valueAt(int)}.
 */
public final class IntObjectMap<V> {

    private int[] keys;
    private Object[] values;
    /** A bit per slot that holds a value ({@link #next}). */
    private long[] used;
    private int size;

    public IntObjectMap(int expected) {
        int cap = Integer.highestOneBit(Math.max(4, expected * 2) - 1) << 1;
        keys = new int[cap];
        values = new Object[cap];
        used = new long[(cap + 63) >>> 6];
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return values.length;
    }

    /**
     * The first slot from {@code from} on that holds a value, or -1: {@code for (int s = next(0); s >= 0; s =
     * next(s + 1))} visits what a loop over every slot visits, in the same order, and passes 64 empty slots at once.
     */
    public int next(int from) {
        int word = from >>> 6;
        if (word >= used.length) {
            return -1;
        }
        long bits = used[word] & (-1L << from);
        while (bits == 0L) {
            if (++word == used.length) {
                return -1;
            }
            bits = used[word];
        }
        return (word << 6) + Long.numberOfTrailingZeros(bits);
    }

    public int keyAt(int slot) {
        return keys[slot];
    }

    @SuppressWarnings("unchecked")
    public V valueAt(int slot) {
        return (V) values[slot];
    }

    @SuppressWarnings("unchecked")
    public V get(int key) {
        int mask = keys.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            Object v = values[i];
            if (v == null) {
                return null;
            }
            if (keys[i] == key) {
                return (V) v;
            }
        }
    }

    public void put(int key, V value) {
        if (value == null) {
            throw new IllegalArgumentException("null values are not supported");
        }
        if ((size + 1) * 2 > keys.length) {
            grow();
        }
        int mask = keys.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            if (values[i] == null) {
                keys[i] = key;
                values[i] = value;
                used[i >>> 6] |= 1L << i;
                size++;
                return;
            }
            if (keys[i] == key) {
                values[i] = value;
                return;
            }
        }
    }

    @SuppressWarnings("unchecked")
    public V remove(int key) {
        int mask = keys.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            Object v = values[i];
            if (v == null) {
                return null;
            }
            if (keys[i] == key) {
                values[i] = null;
                used[i >>> 6] &= ~(1L << i);
                size--;
                // Re-insert the rest of the cluster so lookups keep working (backward-shift by re-insertion).
                for (int j = (i + 1) & mask; values[j] != null; j = (j + 1) & mask) {
                    int k = keys[j];
                    Object moved = values[j];
                    values[j] = null;
                    used[j >>> 6] &= ~(1L << j);
                    size--;
                    put(k, (V) moved);
                }
                return (V) v;
            }
        }
    }

    public void clear() {
        Arrays.fill(values, null);
        Arrays.fill(used, 0L);
        size = 0;
    }

    @SuppressWarnings("unchecked")
    private void grow() {
        int[] oldKeys = keys;
        Object[] oldValues = values;
        keys = new int[oldKeys.length * 2];
        values = new Object[oldValues.length * 2];
        used = new long[(values.length + 63) >>> 6];
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldValues[i] != null) {
                put(oldKeys[i], (V) oldValues[i]);
            }
        }
    }

    private static int mix(int key) {
        int h = key * 0x9E3779B9;
        return h ^ (h >>> 16);
    }
}
