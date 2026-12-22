package com.rajozost.anticheat.core.util;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpscRingTest {

    @Test
    void capacityIsRoundedUpToAPowerOfTwo() {
        assertEquals(2, new SpscRing<>(0).capacity());
        assertEquals(2, new SpscRing<>(2).capacity());
        assertEquals(4, new SpscRing<>(3).capacity());
        assertEquals(64, new SpscRing<>(64).capacity());
        assertEquals(128, new SpscRing<>(65).capacity());
    }

    @Test
    void fullRingRefusesUntilTheConsumerFreesASlot() {
        SpscRing<Integer> ring = new SpscRing<>(4);
        assertTrue(ring.isEmpty());
        assertNull(ring.poll());
        for (int i = 0; i < 4; i++) {
            assertTrue(ring.offer(i));
        }
        assertFalse(ring.offer(99), "full");
        assertEquals(0, ring.poll());
        assertTrue(ring.offer(4), "the producer re-reads the head once the cached one says full");
        for (int i = 1; i <= 4; i++) {
            assertEquals(i, ring.poll());
        }
        assertTrue(ring.isEmpty());
    }

    @Test
    void keepsOrderOverManyWraps() {
        SpscRing<Integer> ring = new SpscRing<>(4);
        int next = 0;
        int expected = 0;
        for (int round = 0; round < 10_000; round++) {
            int burst = 1 + round % 4;
            for (int i = 0; i < burst; i++) {
                assertTrue(ring.offer(next++));
            }
            for (int i = 0; i < burst; i++) {
                assertEquals(expected++, ring.poll());
            }
        }
        assertTrue(ring.isEmpty());
    }

    @Test
    void oneProducerOneConsumerSeeEveryElementInOrder() throws InterruptedException {
        SpscRing<Integer> ring = new SpscRing<>(16);
        int total = 200_000;
        AtomicReference<String> error = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            int expected = 0;
            while (expected < total) {
                Integer v = ring.poll();
                if (v == null) {
                    Thread.yield();
                    continue;
                }
                if (v != expected) {
                    error.set("expected " + expected + " got " + v);
                    return;
                }
                expected++;
            }
        });
        consumer.start();
        for (int i = 0; i < total; ) {
            if (ring.offer(i)) {
                i++;
            } else {
                Thread.yield();
            }
        }
        consumer.join(30_000);
        assertFalse(consumer.isAlive(), "consumer finished");
        assertNull(error.get());
        assertTrue(ring.isEmpty());
    }
}
