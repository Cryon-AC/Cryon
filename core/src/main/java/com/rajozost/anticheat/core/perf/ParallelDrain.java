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
 * <p>Waking a parked worker takes 0.1-0.3 ms until it has taken its first item and the caller is awake again, as long
 * as 10-20 players' drains. So the caller starts alone and wakes workers only once the items left are worth it.
 *
 * <p>Each participant has a lane (0 the caller, 1.. the workers), so a drain can keep its scratch per lane instead of
 * allocating. No allocation per run; the workers park between runs.
 */
public final class ParallelDrain {

    /** One item of a run: {@code lane} is the participant (0 the caller), {@code index} the item. */
    public interface Job {
        void run(int lane, int index);
    }

    /** Items the caller has done before it judges the rest by what they took; no more than these never get help. */
    private static final int MIN_MEASURED = 8;
    /** Work left per participant (the caller included) that makes waking one more worker worth it. */
    private static final long WORTH_NANOS = 300_000L;
    /** {@link #signal}: the low bits hold how many workers the run woke, the others count the runs that woke any. */
    private static final int HELPER_BITS = 8;
    private static final int HELPER_MASK = (1 << HELPER_BITS) - 1;

    private final Thread[] workers;
    private final Consumer<Throwable> errors;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger busy = new AtomicInteger();
    private final LongAdder workerAlloc = new LongAdder();
    private Job job;
    private int count;
    private volatile Thread caller;
    private volatile int signal;
    private volatile boolean stopped;

    /**
     * {@code threads}: workers besides the caller (0: everything on the caller). {@code errors} gets what an item
     * threw; the other items still run.
     */
    public ParallelDrain(int threads, String name, Consumer<Throwable> errors) {
        this.errors = errors;
        workers = new Thread[Math.min(HELPER_MASK, Math.max(0, threads))];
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
        boolean alone = workers.length == 0 || count <= MIN_MEASURED || stopped;
        long start = alone ? 0L : System.nanoTime();
        for (int i = 0; i < count; ) {
            runOne(job, 0, i++);
            if (!alone && i >= MIN_MEASURED && i < count) {
                int helpers = helpers(System.nanoTime() - start, i, count - i);
                if (helpers > 0) {
                    share(job, i, count, helpers);
                    return;
                }
            }
        }
    }

    /** Workers worth waking for {@code left} items when {@code done} took {@code nanos}. */
    private int helpers(long nanos, int done, int left) {
        long work = nanos / done * left;
        return (int) Math.min(Math.min(workers.length, left), work / WORTH_NANOS - 1L);
    }

    /** The items from {@code from} on, by the caller and the first {@code helpers} workers. */
    private void share(Job job, int from, int count, int helpers) {
        this.job = job;
        this.count = count;
        this.caller = Thread.currentThread();
        next.set(from);
        busy.set(helpers);
        // Publishes job, count, next and busy to the workers.
        signal = ((signal >>> HELPER_BITS) + 1) << HELPER_BITS | helpers;
        for (int i = 0; i < helpers; i++) {
            LockSupport.unpark(workers[i]);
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
            int s;
            while ((s = signal) == seen && !stopped) {
                LockSupport.park(this);
            }
            if (stopped) {
                return;
            }
            seen = s;
            if (lane > (s & HELPER_MASK)) {
                continue; // not one of the run's: woken by chance
            }
            long a0 = Perf.threadAllocatedBytes();
            try {
                work(lane, job, count);
            } catch (Throwable t) {
                // work() swallows item and sink failures itself; this only keeps an unexpected throw from killing the
                // worker thread, which would never serve another run.
                report(t);
            } finally {
                // Always count down and wake the caller, so a failure here can never leave it parked for good.
                if (a0 >= 0L) {
                    workerAlloc.add(Perf.threadAllocatedBytes() - a0);
                }
                if (busy.decrementAndGet() == 0) {
                    LockSupport.unpark(caller);
                }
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
            report(t);
        }
    }

    /** Hands a failure to the sink, swallowing a throw from the sink itself (e.g. an OutOfMemoryError while logging),
     *  so neither a worker nor the caller dies on the report. */
    private void report(Throwable t) {
        try {
            errors.accept(t);
        } catch (Throwable ignored) {
            // Nothing safe left to do; dropping it keeps the drain alive.
        }
    }
}
