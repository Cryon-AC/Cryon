package com.rajozost.anticheat.core.util;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded queue for exactly one producer thread and one consumer thread (at a time), without locks and without
 * allocation after construction: the producer publishes a slot by moving the tail, the consumer frees it by moving
 * the head (ordered writes, so everything written to an element before {@link #offer} is visible after {@link #poll}).
 * A full ring refuses the element instead of waiting. Used to hand verdicts from a connection's network thread to the
 * main thread and back.
 */
public final class SpscRing<T> {

    private final Object[] slots;
    private final int mask;
    private final AtomicLong head = new AtomicLong();
    private final AtomicLong tail = new AtomicLong();
    /** Producer only: the head as last read, so a ring with room needs no read of the consumer's index. */
    private long headSeen;

    /** @param capacity rounded up to a power of two */
    public SpscRing(int capacity) {
        int size = Integer.highestOneBit(Math.max(2, capacity) - 1) << 1;
        slots = new Object[size];
        mask = size - 1;
    }

    /** Producer: false (and nothing queued) when the ring is full. */
    public boolean offer(T element) {
        long t = tail.get();
        if (t - headSeen >= slots.length) {
            headSeen = head.get();
            if (t - headSeen >= slots.length) {
                return false;
            }
        }
        slots[(int) (t & mask)] = element;
        tail.lazySet(t + 1);
        return true;
    }

    /** Consumer: the oldest element, or null when empty. */
    @SuppressWarnings("unchecked")
    public T poll() {
        long h = head.get();
        if (h >= tail.get()) {
            return null;
        }
        int i = (int) (h & mask);
        T element = (T) slots[i];
        slots[i] = null;
        head.lazySet(h + 1);
        return element;
    }

    /** Any thread: whether nothing is queued right now. */
    public boolean isEmpty() {
        return head.get() >= tail.get();
    }

    public int capacity() {
        return slots.length;
    }
}
