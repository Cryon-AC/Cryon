package com.rajozost.anticheat.core.perf;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Runs one server tick's drains for many players on several threads while the caller (the main thread) waits and
 * takes its share. The caller blocks until every item is done, so the world does not change meanwhile: the drains read
 * it as they would on the main thread alone, and each player's drain still runs on one thread at a time. What may be
 * shared between items must only be read during {@link #run}, or be thread-safe.
 *
 * <p>Each participant has a lane (0 the caller, 1.. the workers), so a drain can keep its scratch per lane instead of
 * allocating. No allocation per run; the workers park between runs.
 */
public final class ParallelDrain {

    /** One item of a run: {@code lane} is the participant (0 the caller), {@code index} the item. */
    public interface Job {
        void run(int lane, int index);
    }

    /** Fewer items than this run on the caller alone (waking the workers costs more than it saves). */
    private static final int MIN_PARALLEL = 4;

    private final Thread[] workers;
    private final Consumer<Throwable> errors;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger busy = new AtomicInteger();
    private final LongAdder workerAlloc = new LongAdder();
    private Job job;
    private int count;
    private volatile Thread caller;
    private volatile int epoch;
    private volatile boolean stopped;

    /**
     * {@code threads}: workers besides the caller (0: everything on the caller). {@code errors} gets what an item
     * threw; the other items still run.
     */
    public ParallelDrain(int threads, String name, Consumer<Throwable> errors) {
        this.errors = errors;
        workers = new Thread[Math.max(0, threads)];
        for (int i = 0; i < workers.length; i++) {
            final int lane = i + 1;
            Thread t = new Thread(() -> loop(lane), name + "-" + lane);
            t.setDaemon(true);
            workers[i] = t;
            t.start();
        }
    }

    /** {@code auto}: one worker per core beyond the main thread and the network threads' share, at most 3. */
    public static int autoThreads(int cores) {
        return Math.max(0, Math.min(3, cores / 2));
    }

    /** Participants, the caller included: lanes are {@code 0 .. lanes() - 1}. */
    public int lanes() {
        return workers.length + 1;
    }

    /** Runs {@code job} for items {@code 0 .. count - 1} and returns when all are done. Not reentrant. */
    public void run(Job job, int count) {
        if (workers.length == 0 || count < MIN_PARALLEL || stopped) {
            for (int i = 0; i < count; i++) {
                runOne(job, 0, i);
            }
            return;
        }
        this.job = job;
        this.count = count;
        this.caller = Thread.currentThread();
        next.set(0);
        busy.set(workers.length);
        epoch++; // publishes job, count, next and busy to the workers
        for (Thread w : workers) {
            LockSupport.unpark(w);
        }
        work(0, job, count);
        while (busy.get() != 0) {
            LockSupport.parkNanos(this, 100_000L);
        }
        this.job = null;
    }

    /** Heap bytes the workers allocated since the last call (where the JVM measures it per thread). */
    public long takeWorkerAlloc() {
        return workerAlloc.sumThenReset();
    }

    /** Stops the workers; later runs happen on the caller alone. */
    public void stop() {
        stopped = true;
        for (Thread w : workers) {
            LockSupport.unpark(w);
        }
    }

    private void loop(int lane) {
        int seen = 0;
        while (true) {
            int e;
            while ((e = epoch) == seen && !stopped) {
                LockSupport.park(this);
            }
            if (stopped) {
                return;
            }
            seen = e;
            long a0 = Perf.threadAllocatedBytes();
            work(lane, job, count);
            if (a0 >= 0L) {
                workerAlloc.add(Perf.threadAllocatedBytes() - a0);
            }
            if (busy.decrementAndGet() == 0) {
                LockSupport.unpark(caller);
            }
        }
    }

    private void work(int lane, Job job, int count) {
        int i;
        while ((i = next.getAndIncrement()) < count) {
            runOne(job, lane, i);
        }
    }

    private void runOne(Job job, int lane, int index) {
        try {
            job.run(lane, index);
        } catch (Throwable t) {
            errors.accept(t);
        }
    }
}
