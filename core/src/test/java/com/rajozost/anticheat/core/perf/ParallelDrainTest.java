package com.rajozost.anticheat.core.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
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
                // Every third run is long enough for one worker or both.
                long nanos = run % 3 == 0 ? 5_000L + run % 7 * 2_000L : 0L;
                pool.run((lane, i) -> {
                    if (nanos != 0L) {
                        spin(nanos);
                    }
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
    void aShortRunStaysOnTheCallerAndALongOneGetsHelp() {
        ParallelDrain pool = new ParallelDrain(2, "test-drain", t -> {
            throw new AssertionError(t);
        });
        try {
            AtomicInteger helped = new AtomicInteger();
            // 40 items of a microsecond: waking a worker would take longer than the run.
            for (int run = 0; run < 200; run++) {
                pool.run((lane, i) -> {
                    // No yield: on a busy machine that gives the core away, and the item is not a short one.
                    long until = System.nanoTime() + 1_000L;
                    while (System.nanoTime() < until) {
                    }
                    if (lane != 0) {
                        helped.incrementAndGet();
                    }
                }, 40);
            }
            // A stall of the machine may look like work: a few runs, not the rule.
            assertTrue(helped.get() < 40 * 20, "short runs woke the workers: " + helped.get());
            helped.set(0);
            for (int run = 0; run < 20; run++) {
                pool.run((lane, i) -> {
                    spin(200_000L);
                    if (lane != 0) {
                        helped.incrementAndGet();
                    }
                }, 40);
            }
            assertTrue(helped.get() > 20, "long runs got no help: " + helped.get());
        } finally {
            pool.stop();
        }
    }

    private static void spin(long nanos) {
        long until = System.nanoTime() + nanos;
        while (System.nanoTime() < until) {
            Thread.yield();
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
    void aWorkerThatThrowsWhileReportingDoesNotHangTheCaller() {
        // A worker's item throws, and the error sink throws again on that worker (as on an OutOfMemoryError whose
        // logging also fails). The worker must still count down, so the caller returns rather than parking for good.
        Thread[] caller = new Thread[1];
        ParallelDrain pool = new ParallelDrain(3, "test-drain", t -> {
            if (Thread.currentThread() != caller[0]) {
                throw new OutOfMemoryError("while logging");
            }
        });
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                caller[0] = Thread.currentThread();
                pool.run((lane, index) -> {
                    long end = System.nanoTime() + 1_000_000L; // ~1 ms each, so the run shares to the workers
                    while (System.nanoTime() < end) {
                        Thread.yield();
                    }
                    if (lane != 0) {
                        throw new IllegalStateException("item " + index);
                    }
                }, 64);
            });
            // The pool still works after a run in which a worker's item and its report both threw.
            AtomicInteger done = new AtomicInteger();
            pool.run((lane, index) -> done.incrementAndGet(), 40);
            assertEquals(40, done.get(), "the workers survived and serve the next run");
        } finally {
            pool.stop();
        }
    }

    @Test
    void autoKeepsCoresForTheServer() {
        assertEquals(0, ParallelDrain.autoThreads(1));
        assertEquals(1, ParallelDrain.autoThreads(2));
        assertEquals(2, ParallelDrain.autoThreads(4));
        assertEquals(3, ParallelDrain.autoThreads(16));
    }
}
