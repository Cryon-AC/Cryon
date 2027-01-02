package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.util.LogManager;
import java.lang.reflect.Field;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.ComponentLike;

/**
 * Keeps PacketEvents' own logging bounded. The decoder logs one or more warnings for every packet it rejects, through
 * {@link PacketEventsAPI#getLogManager()}; a connection that sends many rejected packets in a short time turns that into
 * a steady stream of log lines, which loads the asynchronous logging thread and the file. The server's ticks are not
 * affected, but the log becomes noisy and grows fast.
 *
 * <p>{@link #install} replaces the API's {@link LogManager} with one that emits the first message in a window, then at
 * most one per minute for each severity, with a short note of how many it dropped. Anything below {@link Level#WARNING}
 * (for example the "Loading packetevents..." line) passes through unchanged.
 */
final class PacketLogLimit {

    static final long INTERVAL_NANOS = 60_000_000_000L;

    private PacketLogLimit() {
    }

    /**
     * Wraps the API's log manager in a rate limiter. The field is {@code private final}, so this goes through
     * reflection; any failure is logged once and leaves the original manager in place.
     */
    static void install(Logger logger, PacketEventsAPI<?> api) {
        try {
            Field field = PacketEventsAPI.class.getDeclaredField("logManager");
            field.setAccessible(true);
            LogManager current = (LogManager) field.get(api);
            if (current instanceof Limited) {
                return;
            }
            field.set(api, new Limited(api, current, System::nanoTime, INTERVAL_NANOS));
        } catch (Throwable t) {
            logger.warning("Could not install the packet log rate limiter: " + t);
        }
    }

    /**
     * One severity's window. Pure logic, so it can be tested with a supplied clock.
     */
    static final class Gate {

        private final long intervalNanos;
        private boolean started;
        private long windowStart;
        private long suppressed;

        Gate(long intervalNanos) {
            this.intervalNanos = intervalNanos;
        }

        /**
         * Records one event at {@code now}. Returns {@code -1} to drop it, or the number of events dropped since the
         * last emit (0 on the first) when it should be emitted.
         */
        synchronized long onEvent(long now) {
            if (!started || now - windowStart >= intervalNanos) {
                long dropped = started ? suppressed : 0L;
                started = true;
                windowStart = now;
                suppressed = 0L;
                return dropped;
            }
            suppressed++;
            return -1L;
        }
    }

    private static final class Limited extends LogManager {

        private final LogManager delegate;
        private final LongSupplier clock;
        private final Gate warnGate;
        private final Gate severeGate;

        Limited(PacketEventsAPI<?> api, LogManager delegate, LongSupplier clock, long intervalNanos) {
            super(api);
            this.delegate = delegate;
            this.clock = clock;
            this.warnGate = new Gate(intervalNanos);
            this.severeGate = new Gate(intervalNanos);
        }

        @Override
        public void log(Level level, ComponentLike message, Throwable throwable) {
            if (level.intValue() < Level.WARNING.intValue()) {
                delegate.log(level, message, throwable);
                return;
            }
            boolean severe = level.intValue() >= Level.SEVERE.intValue();
            long dropped = (severe ? severeGate : warnGate).onEvent(clock.getAsLong());
            if (dropped < 0L) {
                return;
            }
            delegate.log(level, message, throwable);
            if (dropped > 0L) {
                String note = "Suppressed " + dropped + " more packet log message(s) in the last minute.";
                if (severe) {
                    delegate.severe(note);
                } else {
                    delegate.warn(note);
                }
            }
        }
    }
}
