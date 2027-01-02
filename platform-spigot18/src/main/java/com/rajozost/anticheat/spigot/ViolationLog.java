package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.RepeatLimit;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * {@code violations.log}, written by one thread of its own: network threads only queue a line, and a flood is dropped and
 * counted, never waited for. A full file becomes {@code violations.1.log}, and the oldest of {@value #KEPT} goes.
 */
final class ViolationLog {

    private final File file;
    private final Logger logger;
    /** Rate-limits the write-failure warning, so a full disk cannot log one line per violation. */
    private final FailureLog writeFailures;
    /** violations.log lines waiting for the writer thread; beyond this a flood is dropped (counted), never queued. */
    static final int LOG_QUEUE_MAX = 4096;
    /** Writer-queue slots only state saves ({@link #runOnWriter}) may take, so a violation flood never drops one. */
    static final int STATE_SLOTS = 64;
    /** A full or stopped writer queue; thrown without a stack trace, so a flood allocates nothing for it. */
    private static final RejectedExecutionException WRITER_FULL = new RejectedExecutionException("writer queue full") {
        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    };
    /** Characters a file holds before the next one begins, and how many full ones are kept. */
    static final long FILE_MAX = 20_000_000L;
    static final int KEPT = 5;
    /** Lines of one player and rule: this many at once, then one a second. */
    static final int BURST = 100;
    private static final long REPEAT_NANOS = TimeUnit.SECONDS.toNanos(1L);
    /** After a failed rotation the writer keeps the current file and tries to rotate again no sooner than this. */
    private static final long ROTATE_RETRY_NANOS = TimeUnit.MINUTES.toNanos(1L);

    /** A player's lines, so one who fails every tick (stuck in a block, say) does not fill the disk. */
    private static final class Lines {
        final String who;
        final RepeatLimit limit = new RepeatLimit(2 * CheckType.values().length, BURST, REPEAT_NANOS);

        Lines(Violation v) {
            who = v.playerName + " " + v.player;
        }
    }

    private final ConcurrentHashMap<UUID, Lines> lines = new ConcurrentHashMap<>();
    private final AtomicLong droppedLines = new AtomicLong();
    /** Recreated by {@link #start()} after a {@link #stop()}, so the log survives a disable + re-enable of the plugin. */
    private volatile ThreadPoolExecutor logWriter = newWriter();
    // Writer thread only.
    private BufferedWriter log;
    private long written;
    /** Writer thread: set while a rotation has failed, with the nanos of that failure, so a stuck move is retried at most once a minute. */
    private boolean rotateBackoff;
    private long lastRotateFail;
    private final long fileMax;
    private final SimpleDateFormat logTime = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");

    ViolationLog(File file, Logger logger) {
        this(file, logger, FILE_MAX);
    }

    ViolationLog(File file, Logger logger, long fileMax) {
        this.file = file;
        this.logger = logger;
        this.fileMax = fileMax;
        this.writeFailures = new FailureLog(logger);
    }

    private static ThreadPoolExecutor newWriter() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(LOG_QUEUE_MAX), Background.daemon("Cryon-violation-log"), (r, executor) -> {
            throw WRITER_FULL;
        });
    }

    /**
     * (Re)creates the writer thread. A re-enable of the same plugin instance (PlugMan and the like) reuses a service
     * whose writer was shut down on disable; without a fresh one every line would be rejected and counted as dropped.
     */
    void start() {
        if (logWriter.isShutdown()) {
            log = null;
            logWriter = newWriter();
        }
    }

    /**
     * The violations.log writer thread (one thread: tasks run in order), for state saves. Never dropped for a flood of
     * lines ({@link #STATE_SLOTS}); false only once the writer has stopped, and the task is then not run.
     */
    boolean runOnWriter(Runnable task) {
        try {
            logWriter.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    /**
     * Any thread: the line is formatted and written on the writer thread, never on a network thread. Beyond
     * {@link #BURST} lines of the same rule most are only counted, and the next line says how many.
     */
    void write(Violation v, String note, long nanos) {
        int skipped = lines.computeIfAbsent(v.player, k -> new Lines(v)).limit
                .take(2 * v.check.ordinal() + (v.confirmed ? 1 : 0), nanos);
        if (skipped >= 0) {
            writeLine(System.currentTimeMillis(), v, skipped == 0 ? note : note + ", " + skipped + " more not written");
        }
    }

    /** The player left: says how many lines were left out since the last one. */
    void forget(UUID player) {
        Lines l = lines.remove(player);
        for (int i = 0; l != null && i < l.limit.keys(); i++) {
            int skipped = l.limit.takeHeld(i);
            if (skipped > 0) {
                CheckType type = CheckType.values()[i / 2];
                writeLine(System.currentTimeMillis(), null, l.who + " " + Check.of(type).label() + "(" + Check.rule(type)
                        + ") " + skipped + " more not written");
            }
        }
    }

    private static String format(Violation v) {
        return v.playerName + " " + v.player + " " + Check.of(v.check).label() + "(" + Check.rule(v.check) + ") count="
                + v.count + " confirmed=" + v.confirmed
                + String.format(Locale.ROOT, " buffer=%.2f magnitude=%.4f ping=%s ", v.buffer, v.magnitude,
                v.pingNanos < 0 ? "-" : String.format(Locale.ROOT, "%.1fms", v.pingNanos / 1e6)) + v.detail;
    }

    /**
     * Queues one line ({@code v} formatted with {@code text} as a note, or {@code text}). The file is flushed once the queue is empty, not per
     * line, so a burst of violations costs one write. A full queue drops lines and says how many in the next line.
     */
    void writeLine(long millis, Violation v, String text) {
        if (logWriter.getQueue().remainingCapacity() <= STATE_SLOTS) {
            droppedLines.incrementAndGet();
            return;
        }
        try {
            queueLine(millis, v, text);
        } catch (RejectedExecutionException e) {
            droppedLines.incrementAndGet();
        }
    }

    private void queueLine(long millis, Violation v, String text) {
        logWriter.execute(() -> {
            if (log != null && written >= fileMax
                    && (!rotateBackoff || System.nanoTime() - lastRotateFail >= ROTATE_RETRY_NANOS)) {
                try {
                    nextFile();
                    rotateBackoff = false;
                } catch (IOException e) {
                    // The move failed (a full disk, or the file held open elsewhere). Keep writing to the current
                    // file rather than losing the line, warn once, and try again no sooner than a minute from now.
                    rotateBackoff = true;
                    lastRotateFail = System.nanoTime();
                    writeFailures.failed("Rotating violations.log", e);
                }
            }
            try {
                if (log == null) {
                    log = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true),
                            StandardCharsets.UTF_8), 1 << 14);
                    written = file.length();
                }
                String time = logTime.format(new Date(millis));
                long dropped = droppedLines.getAndSet(0L);
                if (dropped > 0) {
                    log.write(time + " " + dropped + " lines dropped (log queue full)");
                    log.newLine();
                }
                log.write(time);
                log.write(' ');
                String line = v != null ? (text == null ? format(v) : format(v) + " [" + text + "]") : text;
                log.write(line);
                log.newLine();
                written += time.length() + line.length() + 2;
                if (logWriter.getQueue().isEmpty()) {
                    log.flush();
                }
            } catch (IOException e) {
                writeFailures.failed("Writing violations.log", e);
            }
        });
    }

    /** Writer thread: the full file moves one on. One that cannot (open elsewhere on Windows) is written on. */
    private void nextFile() throws IOException {
        BufferedWriter full = log;
        log = null;
        full.close();
        written = 0L;
        for (int n = KEPT; n > 0; n--) {
            Path from = n == 1 ? file.toPath() : numbered(n - 1);
            if (Files.exists(from)) {
                Files.move(from, numbered(n), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private Path numbered(int n) {
        return file.toPath().resolveSibling(file.getName().replace(".log", "." + n + ".log"));
    }

    /** Every queued line runs first; past 2 s the rest is dropped. False if the writer is still busy. */
    boolean stop() {
        logWriter.shutdown();
        try {
            if (logWriter.awaitTermination(2, TimeUnit.SECONDS)) {
                return true;
            }
            logWriter.shutdownNow();
            return logWriter.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Only once {@link #stop} returned true: the file belongs to the writer until then. */
    void close() {
        try {
            if (log != null) {
                log.close();
            }
        } catch (IOException ignored) {
            // Shutting down.
        }
    }
}
