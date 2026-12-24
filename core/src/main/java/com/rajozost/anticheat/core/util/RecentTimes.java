package com.rajozost.anticheat.core.util;

/**
 * When something last happened ({@code System.nanoTime()}), in the order it did: a ring of the last ones. O(1) to add,
 * no allocation.
 */
public final class RecentTimes {

    private final long[] times;
    private long added;

    /** {@code capacity}: a power of two. */
    public RecentTimes(int capacity) {
        if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("not a power of two: " + capacity);
        }
        times = new long[capacity];
    }

    /** Returns the slot it took: where an array of the same length keeps what belongs to it. */
    public int add(long nanos) {
        int slot = (int) (added++ & times.length - 1);
        times[slot] = nanos;
        return slot;
    }

    /** How many are remembered. */
    public int size() {
        return (int) Math.min(added, times.length);
    }

    /** The slot of the {@code k}th newest, from 1 to {@link #size}. */
    public int slot(int k) {
        return (int) (added - k & times.length - 1);
    }

    /** The {@code k}th newest, from 1 to {@link #size}. */
    public long get(int k) {
        return times[slot(k)];
    }

    /** How many came at most {@code window} before {@code now}: the first of them is the oldest. */
    public int within(long now, long window) {
        int n = 0;
        while (n < size() && now - get(n + 1) <= window) {
            n++;
        }
        return n;
    }

    /** The newest at or before {@code nanos}, or {@link Stamps#NEVER} if none is remembered. */
    public long atOrBefore(long nanos) {
        for (int k = 1; k <= size(); k++) {
            if (get(k) - nanos <= 0L) {
                return get(k);
            }
        }
        return Stamps.NEVER;
    }

    /**
     * The longest time without one from the last before {@code since} on, the time still open at {@code now} included;
     * -1 if they are not remembered that far back. Those of {@code others} (or null) count too, as far as they go back.
     */
    public long longestGap(long since, long now, RecentTimes others) {
        int remembered = others == null ? 0 : others.size();
        long longest = 0L;
        long next = now;
        int other = 1;
        for (int k = 1; k <= size(); k++) {
            long t = get(k);
            for (; other <= remembered && others.get(other) - t > 0L; other++) {
                long o = others.get(other);
                longest = Math.max(longest, next - o);
                if (o - since < 0L) {
                    return longest;
                }
                next = o;
            }
            longest = Math.max(longest, next - t);
            if (k > 1 && t - since < 0L) {
                return longest;
            }
            next = t;
        }
        return -1L;
    }

    public void clear() {
        added = 0L;
    }
}
