package com.rajozost.anticheat.core.check.wall;

/** Cells the platform is about to send again ({@link BlockSync#resent}), newest last in a ring, by its lock. */
final class Resends {
    static final int RESENDS = 64;
    /** A cell's write must follow within this. */
    static final long RESEND_NANOS = 1_000_000_000L;
    private final long[] keys = new long[RESENDS];
    private final int[] states = new int[RESENDS];
    private final long[] sentAt = new long[RESENDS];
    private int next;
    private int count;

    void add(long key, int state, long nanos) {
        keys[next] = key;
        states[next] = state;
        sentAt[next] = nanos;
        next = (next + 1) % RESENDS;
        if (count < RESENDS) {
            count++;
        }
    }

    /** True if this write is a waiting one; it does not wait any more. */
    boolean take(long key, int state, long nanos) {
        for (int k = 1; k <= count; k++) {
            int i = (next - k + RESENDS) % RESENDS;
            if (keys[i] == key && states[i] == state && sentAt[i] != Long.MIN_VALUE
                    && nanos - sentAt[i] <= RESEND_NANOS) {
                sentAt[i] = Long.MIN_VALUE;
                return true;
            }
        }
        return false;
    }
}
