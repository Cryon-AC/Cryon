package com.rajozost.anticheat.spigot;

/**
 * Which pings on their way to one client are ours. Another anti-cheat on the server pings with the same ids (window 0
 * below 0), so an id alone does not tell. The client answers in the order it was asked: an answer belongs to the oldest
 * ping with its id. {@link OwnPackets} notes every id it makes, and gives none that another plugin's ping waits for.
 */
final class PingLog {

    /** {@link #answered}: our ping, another plugin's, or none that we saw. */
    static final int OWN = 0;
    static final int OTHER = 1;
    static final int NONE = 2;

    private static final int FIRST_CAPACITY = 64;
    /** Beyond what {@code LatencyTracker} waits for, with as many of two other plugins' pings. */
    private static final int MOST = 4096;
    /** In {@link #waiting}: another plugin's ping, and one that was answered out of order. The low 15 bits are the id. */
    private static final int OTHERS = 1 << 16;
    private static final int TAKEN = 1 << 17;
    private static final int ID_BITS = 0x7FFF;

    /** One bit per id: made by us, not written yet. */
    private final long[] made = new long[(ID_BITS + 1) / Long.SIZE];
    private int[] waiting = new int[FIRST_CAPACITY];
    private int head;
    private int size;
    private int others;
    /** Pings were dropped, and their answers may still come: until a later one is answered. */
    private boolean dropped;

    /** Whether {@code id} is one of those that we and others ping with: a negative short. */
    static boolean shared(int id) {
        return id < 0 && id >= Short.MIN_VALUE;
    }

    private static int bits(int id) {
        return -id & ID_BITS;
    }

    /** Any thread: {@code id} is ours from now on. False, and not noted, if another plugin's ping with it waits. */
    synchronized boolean make(short id) {
        if (others > 0 && find(bits(id) | OTHERS) >= 0) {
            return false;
        }
        made[bits(id) >> 6] |= 1L << bits(id);
        return true;
    }

    /** Network thread: a ping is being written. {@code answered}: the client answers it. True if it is ours. */
    synchronized boolean written(int id, boolean answered) {
        int bits = bits(id);
        long bit = 1L << bits;
        boolean own = (made[bits >> 6] & bit) != 0L;
        made[bits >> 6] &= ~bit;
        if (own || answered) {
            add(own ? bits : bits | OTHERS);
        }
        return own;
    }

    /** Network thread: whose ping the client answers, which then waits no more. One that is no {@link #shared} id is another's. */
    synchronized int answered(int id) {
        if (!shared(id)) {
            return OTHER;
        }
        int bits = bits(id);
        for (int i = 0; i < size; i++) {
            int ping = at(i);
            if ((ping & TAKEN) != 0 || (ping & ID_BITS) != bits) {
                continue;
            }
            if ((ping & OTHERS) == 0) {
                // The client is past everything before it: another plugin took those answers.
                drop(i + 1);
                dropped = false;
                return OWN;
            }
            waiting[slot(i)] = ping | TAKEN;
            while (size > 0 && (at(0) & TAKEN) != 0) {
                drop(1);
            }
            return OTHER;
        }
        return dropped ? OTHER : NONE;
    }

    private int slot(int i) {
        return head + i & waiting.length - 1;
    }

    private int at(int i) {
        return waiting[slot(i)];
    }

    private int find(int ping) {
        for (int i = 0; i < size; i++) {
            if (at(i) == ping) {
                return i;
            }
        }
        return -1;
    }

    private void add(int ping) {
        if (size == waiting.length) {
            if (size == MOST) {
                drop(1);
                dropped = true;
            } else {
                grow();
            }
        }
        waiting[slot(size++)] = ping;
        others += (ping & OTHERS) != 0 ? 1 : 0;
    }

    private void drop(int count) {
        for (int i = 0; i < count; i++) {
            others -= (at(i) & OTHERS) != 0 ? 1 : 0;
        }
        head = slot(count);
        size -= count;
    }

    private void grow() {
        int[] larger = new int[waiting.length * 2];
        for (int i = 0; i < size; i++) {
            larger[i] = at(i);
        }
        waiting = larger;
        head = 0;
    }
}
