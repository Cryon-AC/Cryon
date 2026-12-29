package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Time in which the machine ran others is no work, or the kernel's word about lost packets comes too seldom. */
class WorkTimeTest {

    private static final long MS = 1_000_000L;

    @Test
    void waitingIsNoWork() throws InterruptedException {
        WorkTime work = new WorkTime();
        work.start();
        TimeUnit.MILLISECONDS.sleep(100L);
        assertTrue(work.nanos() < 50L * MS, "worked " + work.nanos());
    }

    @Test
    void workingIs() {
        WorkTime work = new WorkTime();
        work.start();
        long end = System.nanoTime() + 10_000L * MS;
        while (work.nanos() < 5L * MS && System.nanoTime() < end) {
            Thread.yield();
        }
        assertTrue(work.nanos() >= 5L * MS, "worked " + work.nanos());
    }
}
