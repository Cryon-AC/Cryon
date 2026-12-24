package com.rajozost.anticheat.core.util;

/** Whether each of the last events was of a kind, and how many were. O(1), no allocation. */
public final class RecentFlags {

    private final boolean[] flags;
    private int next;
    private int size;
    private int count;

    public RecentFlags(int capacity) {
        flags = new boolean[capacity];
    }

    public void add(boolean flag) {
        count += (flag ? 1 : 0) - (flags[next] ? 1 : 0);
        flags[next] = flag;
        next = (next + 1) % flags.length;
        size = Math.min(flags.length, size + 1);
    }

    /** How many events are remembered. */
    public int size() {
        return size;
    }

    /** How many of them were. */
    public int count() {
        return count;
    }
}
