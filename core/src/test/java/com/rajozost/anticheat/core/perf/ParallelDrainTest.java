package com.rajozost.anticheat.core.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;

class ParallelDrainTest {

    @Test
    void everyItemOnceOnEveryRun() {
        ParallelDrain pool = new ParallelDrain(3, "test-drain", t -> {
            throw new AssertionError(t);
        });
        try {
            assertEquals(4, pool.lanes());
            for (int run = 0; run < 2000; run++) {
                int count = run % 300;
                AtomicIntegerArray seen = new AtomicIntegerArray(Math.max(1, count));
                pool.run((lane, i) -> {
                    assertTrue(lane >= 0 && lane < 4);
                    seen.incrementAndGet(i);
                }, count);
                for (int i = 0; i < count; i++) {
                    assertEquals(1, seen.get(i), "run " + run + " item " + i);
                }
            }
        } finally {
            pool.stop();
        }
    }

    @Test
    void writesOfTheItemsAreVisibleToTheCaller() {
        ParallelDrain pool = new ParallelDrain(2, "test-drain", t -> {
            throw new AssertionError(t);
        });
        try {
            long[] out = new long[500];
            for (int run = 1; run <= 200; run++) {
                final int r = run;
                pool.run((lane, i) -> out[i] = (long) r * i, out.length);
                for (int i = 0; i < out.length; i++) {
                    assertEquals((long) run * i, out[i]);
                }
            }
        } finally {
            pool.stop();
        }
    }

    @Test
    void aFailingItemDoesNotStopTheOthers() {
        AtomicInteger errors = new AtomicInteger();
        ParallelDrain pool = new ParallelDrain(2, "test-drain", t -> errors.incrementAndGet());
        try {
            AtomicInteger done = new AtomicInteger();
            pool.run((lane, i) -> {
                if (i % 10 == 0) {
                    throw new IllegalStateException("item " + i);
                }
                done.incrementAndGet();
            }, 100);
            assertEquals(10, errors.get());
            assertEquals(90, done.get());
        } finally {
            pool.stop();
        }
    }

    @Test
    void withoutWorkersEverythingRunsOnTheCaller() {
        ParallelDrain pool = new ParallelDrain(0, "test-drain", t -> {
            throw new AssertionError(t);
        });
        Thread caller = Thread.currentThread();
        AtomicInteger n = new AtomicInteger();
        pool.run((lane, i) -> {
            assertEquals(0, lane);
            assertTrue(Thread.currentThread() == caller);
            n.incrementAndGet();
        }, 50);
        assertEquals(50, n.get());
    }

    @Test
    void autoKeepsCoresForTheServer() {
        assertEquals(0, ParallelDrain.autoThreads(1));
        assertEquals(1, ParallelDrain.autoThreads(2));
        assertEquals(2, ParallelDrain.autoThreads(4));
        assertEquals(3, ParallelDrain.autoThreads(16));
    }
}
