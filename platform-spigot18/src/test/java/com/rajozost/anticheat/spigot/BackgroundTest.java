package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BackgroundTest {

    @Test
    void aRepeatedTaskThatThrowsRunsAgain() throws InterruptedException {
        ScheduledThreadPoolExecutor thread = new ScheduledThreadPoolExecutor(1);
        CountDownLatch runs = new CountDownLatch(2);
        CountDownLatch warnings = new CountDownLatch(2);
        try {
            thread.scheduleWithFixedDelay(Background.guarded(() -> {
                runs.countDown();
                throw new IllegalStateException("again");
            }, failure -> warnings.countDown()), 0L, 1L, TimeUnit.MILLISECONDS);
            assertTrue(runs.await(5L, TimeUnit.SECONDS), "the first failure ended the schedule");
            assertTrue(warnings.await(5L, TimeUnit.SECONDS), "told");
        } finally {
            thread.shutdownNow();
        }
    }
}
