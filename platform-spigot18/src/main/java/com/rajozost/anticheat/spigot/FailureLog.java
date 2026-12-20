package com.rajozost.anticheat.spigot;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Logs failures that can repeat every tick (a broken main-tick part or drain): per label the first one with its stack
 * trace, then at most one a minute, with the number left out since. A synchronous log handler writing 20 stack traces a
 * second (or one per player per tick from a drain) would cost the server more than the failure itself. Any thread; the
 * work and the lock happen only on a failure.
 */
final class FailureLog {

    static final long INTERVAL_NANOS = 60_000_000_000L;

    private final Logger logger;
    private final LongSupplier clock;
    /** Per label: nanos of the last line, failures left out since. */
    private final Map<String, long[]> labels = new HashMap<>();

    FailureLog(Logger logger) {
        this(logger, System::nanoTime);
    }

    FailureLog(Logger logger, LongSupplier clock) {
        this.logger = logger;
        this.clock = clock;
    }

    synchronized void failed(String label, Throwable t) {
        long now = clock.getAsLong();
        long[] s = labels.get(label);
        if (s == null) {
            labels.put(label, new long[] {now, 0L});
            logger.log(Level.SEVERE, label + " failed", t);
            return;
        }
        if (now - s[0] < INTERVAL_NANOS) {
            s[1]++;
            return;
        }
        logger.log(Level.SEVERE, label + " failed again (" + (s[1] + 1) + " times since the last report a minute ago)", t);
        s[0] = now;
        s[1] = 0L;
    }
}
