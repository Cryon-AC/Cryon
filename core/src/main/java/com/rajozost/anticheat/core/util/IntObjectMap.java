package com.rajozost.anticheat.core.util;

import java.util.Arrays;

/**
 * Open-addressing {@code int -> V} map without boxing. Single-threaded. Iteration is via {@link #capacity()},
 * {@link #keyAt(int)} and {@link #valueAt(int)}, skipping null values.
 */
public final class IntObjectMap<V> {

    private int[] keys;
    private Object[] values;
    private int size;

    public IntObjectMap(int expected) {
        int cap = Integer.highestOneBit(Math.max(4, expected * 2) - 1) << 1;
        keys = new int[cap];
        values = new Object[cap];
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return values.length;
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
                size--;
                // Re-insert the rest of the cluster so lookups keep working (backward-shift by re-insertion).
                for (int j = (i + 1) & mask; values[j] != null; j = (j + 1) & mask) {
                    int k = keys[j];
                    Object moved = values[j];
                    values[j] = null;
                    size--;
                    put(k, (V) moved);
                }
                return (V) v;
            }
        }
    }

    public void clear() {
        Arrays.fill(values, null);
        size = 0;
    }

    @SuppressWarnings("unchecked")
    private void grow() {
        int[] oldKeys = keys;
        Object[] oldValues = values;
        keys = new int[oldKeys.length * 2];
        values = new Object[oldValues.length * 2];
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
