package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** One look that fails must not end the kernel's data for every player until the next restart. */
class SocketSamplerTest {

    private final Logger log = Logger.getAnonymousLogger();
    private final SocketSampler sampler = new SocketSampler(null, log, null, null, 0L);
    private int warnings;
    private int told;
    private int looks;

    SocketSamplerTest() {
        log.setUseParentHandlers(false);
        log.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) {
                    warnings++;
                } else {
                    told++;
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        // An interrupted thread does not wait between the looks.
        Thread.currentThread().interrupt();
    }

    @AfterEach
    void waitsAgain() {
        Thread.interrupted();
    }

    @Test
    void failuresBetweenLooksThatWorkAreNoReasonToWarn() {
        sampler.look(() -> {
            if (++looks == 200) {
                sampler.stop();
            }
            if (looks % 3 == 0) {
                return true;
            }
            if (looks % 3 == 1) {
                throw new IllegalStateException("a player left");
            }
            throw new IOException("busy");
        });
        assertEquals(200, looks);
        assertEquals(0, warnings);
        // The first failure, with where it came from.
        assertEquals(1, told);
    }

    @Test
    void itWarnsOnceAndGoesOnWhenItCanReadAgain() {
        int broken = 5 * SocketSampler.MAX_FAILURES;
        sampler.look(() -> {
            if (++looks <= broken) {
                throw new IOException("too many open files");
            }
            if (looks == broken + 10) {
                sampler.stop();
            }
            return true;
        });
        assertEquals(broken + 10, looks);
        assertEquals(1, warnings);
        // The first failure, and that it works again.
        assertEquals(2, told);
    }
}
