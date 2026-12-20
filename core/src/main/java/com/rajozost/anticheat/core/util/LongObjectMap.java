package com.rajozost.anticheat.core.util;

import java.util.Arrays;

/**
 * Open-addressing {@code long -> V} map without boxing (linear probing, at most half full, removal by backward shift).
 * Single-threaded. Null values are not stored. Iteration: slots {@code 0 .. capacity() - 1}, skipping a null
 * {@link #valueAt}; remove found keys after the scan, not during it (a removal moves later entries back).
 */
public final class LongObjectMap<V> {

    private static final int MIN_CAPACITY = 16;

    private long[] keys;
    private Object[] values;
    private int size;
    /** Key 0 (a free slot in the table) is kept on the side. */
    private Object zeroValue;

    public LongObjectMap() {
        keys = new long[MIN_CAPACITY];
        values = new Object[MIN_CAPACITY];
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    @SuppressWarnings("unchecked")
    public V get(long key) {
        if (key == 0L) {
            return (V) zeroValue;
        }
        long[] k = keys;
        int mask = k.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            long at = k[i];
            if (at == key) {
                return (V) values[i];
            }
            if (at == 0L) {
                return null;
            }
        }
    }

    public boolean containsKey(long key) {
        return get(key) != null;
    }

    /** Sets {@code key} to {@code value} (not null); returns the value it had, or null. */
    @SuppressWarnings("unchecked")
    public V put(long key, V value) {
        if (value == null) {
            throw new NullPointerException("value");
        }
        if (key == 0L) {
            Object old = zeroValue;
            if (old == null) {
                size++;
            }
            zeroValue = value;
            return (V) old;
        }
        long[] k = keys;
        int mask = k.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            long at = k[i];
            if (at == key) {
                Object old = values[i];
                values[i] = value;
                return (V) old;
            }
            if (at == 0L) {
                k[i] = key;
                values[i] = value;
                if (++size * 2 > k.length) {
                    grow();
                }
                return null;
            }
        }
    }

    /** Removes {@code key}; returns the value it had, or null. */
    @SuppressWarnings("unchecked")
    public V remove(long key) {
        if (key == 0L) {
            Object old = zeroValue;
            if (old != null) {
                zeroValue = null;
                size--;
            }
            return (V) old;
        }
        long[] k = keys;
        int mask = k.length - 1;
        for (int i = mix(key) & mask; ; i = (i + 1) & mask) {
            long at = k[i];
            if (at == 0L) {
                return null;
            }
            if (at == key) {
                Object old = values[i];
                shiftBack(i);
                size--;
                return (V) old;
            }
        }
    }

    /** Table slots, for iteration with {@link #keyAt} and {@link #valueAt}; the zero key is {@link #zeroValue()}. */
    public int capacity() {
        return keys.length;
    }

    public long keyAt(int slot) {
        return keys[slot];
    }

    /** The value in {@code slot}, or null if the slot is free. */
    @SuppressWarnings("unchecked")
    public V valueAt(int slot) {
        return (V) values[slot];
    }

    /** The value of key 0, or null. */
    @SuppressWarnings("unchecked")
    public V zeroValue() {
        return (V) zeroValue;
    }

    /** Empties the map; a table grown past {@code keepCapacity} slots is given back. */
    public void clear(int keepCapacity) {
        if (keys.length > Math.max(MIN_CAPACITY, keepCapacity)) {
            keys = new long[MIN_CAPACITY];
            values = new Object[MIN_CAPACITY];
        } else if (size > 0) {
            Arrays.fill(keys, 0L);
            Arrays.fill(values, null);
        }
        size = 0;
        zeroValue = null;
    }

    public void clear() {
        clear(MIN_CAPACITY);
    }

    /** Linear probing's deletion: entries after the freed slot that probed past it move back into it. */
    private void shiftBack(int free) {
        long[] k = keys;
        Object[] v = values;
        int mask = k.length - 1;
        int i = free;
        while (true) {
            i = (i + 1) & mask;
            long at = k[i];
            if (at == 0L) {
                break;
            }
            int home = mix(at) & mask;
            // Moves back unless its home lies cyclically in (free, i].
            if (free <= i ? (home <= free || home > i) : (home <= free && home > i)) {
                k[free] = at;
                v[free] = v[i];
                free = i;
            }
        }
        k[free] = 0L;
        v[free] = null;
    }

    private void grow() {
        long[] oldKeys = keys;
        Object[] oldValues = values;
        long[] k = new long[oldKeys.length * 2];
        Object[] v = new Object[k.length];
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
