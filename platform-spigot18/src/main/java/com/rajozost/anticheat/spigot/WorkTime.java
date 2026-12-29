package com.rajozost.anticheat.spigot;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/**
 * How long a thread worked, without the time in which a busy machine ran others in the middle of it. By the clock only
 * where the JVM does not count that. For one thread. No allocation.
 */
final class WorkTime {

    /** Null if the JVM does not count. */
    private final ThreadMXBean threads;
    private long clock;
    private long worked;

    WorkTime() {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        threads = bean.isCurrentThreadCpuTimeSupported() ? bean : null;
    }

    void start() {
        clock = System.nanoTime();
        worked = worked();
    }

    /** Since {@link #start}. */
    long nanos() {
        long now = worked();
        return now < 0L || worked < 0L ? System.nanoTime() - clock : now - worked;
    }

    /** -1: not known (an administrator may switch it off). */
    private long worked() {
        return threads == null ? -1L : threads.getCurrentThreadCpuTime();
    }
}
