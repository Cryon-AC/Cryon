package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureLogTest {

    @Test
    void repeatsAreLoggedOnceAMinutePerLabel() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        List<LogRecord> lines = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                lines.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        long[] now = {0L};
        FailureLog log = new FailureLog(logger, () -> now[0]);
        RuntimeException e = new IllegalStateException("broken");
        // 20 ticks a second for two minutes from a broken part, and a drain that fails once.
        for (int tick = 0; tick <= 2400; tick++) {
            now[0] = tick * 50_000_000L;
            log.failed("Main-thread work (Velocity)", e);
            if (tick == 100) {
                log.failed("Drain", e);
            }
        }
        assertEquals(4, lines.size());
        assertEquals("Main-thread work (Velocity) failed", lines.get(0).getMessage());
        assertNotNull(lines.get(0).getThrown());
        assertEquals("Drain failed", lines.get(1).getMessage());
        assertTrue(lines.get(2).getMessage().contains("1200 times"), lines.get(2).getMessage());
        assertTrue(lines.get(3).getMessage().contains("1200 times"), lines.get(3).getMessage());
    }
}
