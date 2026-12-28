package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.replay.ContinuousRecorder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The files of the constant recording, {@code <time>_<pseudonym>.actrace.gz}: the network threads hand over filled
 * chunks, one background thread compresses and writes them and keeps the folder under its limits, oldest files first.
 * At most {@link #MAX_WAITING} chunks wait for a slow disk; beyond that, and while the folder or the disk is full, there
 * is no room and the recorders pause.
 */
final class RecordingStore {

    static final String SUFFIX = ".actrace.gz";
    /** Added to a file that is still being written. */
    static final String OPEN = ".part";
    static final int CHUNK = 32 * 1024;
    private static final int MAX_WAITING = 256;
    /** The server's own files need room too: nothing is written while the disk has less than this left. */
    private static final long MIN_FREE_BYTES = 1L << 30;

    private final File dir;
    private final Consumer<String> warn;
    private final ThreadPoolExecutor worker;
    private final ArrayBlockingQueue<byte[]> spare = new ArrayBlockingQueue<>(64);
    private final AtomicInteger waiting = new AtomicInteger();
    private volatile long maxBytes = Long.MAX_VALUE;
    private volatile long maxAgeMillis;
    private volatile boolean full;
    private volatile long bytes;
    private volatile int count;

    // Background thread only.
    private final GzipMembers gzip = new GzipMembers();
    private final SimpleDateFormat stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS");
    /** Finished files, oldest first. */
    private final ArrayDeque<Finished> finished = new ArrayDeque<>();
    private boolean scanned;
    private boolean warned;

    private static final class Finished {
        final File file;
        final long size;
        final long ended;

        Finished(File file, long size, long ended) {
            this.file = file;
            this.size = size;
            this.ended = ended;
        }
    }

    RecordingStore(File dir, Consumer<String> warn) {
        this.dir = dir;
        this.warn = warn;
        // Unbounded, but it never holds more than MAX_WAITING chunks and the ends of the open files.
        this.worker = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                Background.daemon("Cryon-recordings"), (task, e) -> { });
        worker.allowCoreThreadTimeOut(true);
    }

    void limits(long maxBytes, long maxAgeMillis) {
        this.maxBytes = maxBytes;
        this.maxAgeMillis = maxAgeMillis;
        // Off and never used: not even the thread is started.
        if (dir.isDirectory()) {
            worker.execute(this::trim);
        }
    }

    File dir() {
        return dir;
    }

    /** Any thread: what the folder holds now. */
    long bytes() {
        return bytes;
    }

    /** Any thread: finished files. */
    int count() {
        return count;
    }

    /** Any thread: nothing is written now, the folder or the disk is full. */
    boolean full() {
        return full;
    }

    /** Network thread: a new recording of {@code pseudonym}, or null while there is no room. */
    ContinuousRecorder.Trace open(String pseudonym) {
        // Also deletes what has become too old, and finds out whether there is room again.
        worker.execute(this::trim);
        return full ? null : new Recording(pseudonym, System.currentTimeMillis());
    }

    /** Writes what is waiting, for at most {@code seconds}. */
    void close(int seconds) {
        worker.shutdown();
        try {
            if (worker.awaitTermination(seconds, TimeUnit.SECONDS)) {
                gzip.end();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- background thread -----------------------------------------------------------------------------------------

    /** The files of earlier runs; one a crash left open ends where it was cut. */
    private void scan() {
        scanned = true;
        File[] files = dir.listFiles((d, n) -> n.endsWith(SUFFIX) || n.endsWith(SUFFIX + OPEN));
        if (files == null) {
            return;
        }
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            File done = f;
            if (f.getName().endsWith(OPEN)) {
                done = new File(dir, f.getName().substring(0, f.getName().length() - OPEN.length()));
                if (!f.renameTo(done)) {
                    done = f;
                }
            }
            bytes += done.length();
            finished.addLast(new Finished(done, done.length(), done.lastModified()));
        }
        count = finished.size();
    }

    /**
     * Deletes the oldest finished files while there are too many bytes or they are too old. The first call finds the files
     * of earlier runs.
     */
    private void trim() {
        if (!scanned) {
            scan();
        }
        long oldest = maxAgeMillis <= 0L ? Long.MIN_VALUE : System.currentTimeMillis() - maxAgeMillis;
        boolean stuck = false;
        while (!stuck && !finished.isEmpty() && (bytes > maxBytes || finished.peekFirst().ended < oldest)) {
            Finished f = finished.peekFirst();
            try {
                Files.deleteIfExists(f.file.toPath());
                finished.removeFirst();
                bytes -= f.size;
            } catch (IOException e) {
                // Open in another program (Windows): tried again at the next trim.
                stuck = true;
                warn("cannot delete " + f.file.getName() + " (" + e + ")");
            }
        }
        count = finished.size();
        // 0: the system does not say.
        long free = dir.getUsableSpace();
        boolean low = free > 0L && free < MIN_FREE_BYTES;
        if (low) {
            warn("less than 1 GB free on the disk; recording pauses until there is more");
        }
        full = low || bytes > maxBytes;
    }

    /** One line until something has been written again. */
    private void warn(String what) {
        if (!warned) {
            warned = true;
            warn.accept("Recording: " + what);
        }
    }

    /** One file. The network thread fills its chunks, the background thread has the rest. */
    private final class Recording implements ContinuousRecorder.Trace {

        private final String pseudonym;
        private final long started;
        private volatile boolean failed;
        // Background thread only.
        private File part;
        private OutputStream out;
        private long size;

        Recording(String pseudonym, long started) {
            this.pseudonym = pseudonym;
            this.started = started;
        }

        @Override
        public byte[] chunk() {
            if (failed || full || waiting.get() >= MAX_WAITING) {
                return null;
            }
            byte[] c = spare.poll();
            return c == null ? new byte[CHUNK] : c;
        }

        @Override
        public void write(byte[] chunk, int length) {
            waiting.incrementAndGet();
            worker.execute(() -> append(chunk, length));
        }

        @Override
        public void end() {
            worker.execute(this::finish);
        }

        private void append(byte[] chunk, int length) {
            try {
                if (failed) {
                    return;
                }
                if (out == null) {
                    Files.createDirectories(dir.toPath());
                    part = new File(dir, stamp.format(new Date(started)) + "_" + pseudonym + SUFFIX + OPEN);
                    out = new FileOutputStream(part);
                }
                int n = gzip.write(chunk, length, out);
                size += n;
                bytes += n;
                warned = false;
                if (bytes > maxBytes) {
                    trim();
                }
            } catch (IOException e) {
                failed = true;
                warn("cannot write to " + dir + " (" + e + ")");
            } finally {
                waiting.decrementAndGet();
                spare.offer(chunk);
            }
        }

        private void finish() {
            if (out == null) {
                return;
            }
            String name = part.getName();
            File done = new File(dir, name.substring(0, name.length() - OPEN.length()));
            try {
                out.close();
                Files.move(part.toPath(), done.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                warn("cannot finish " + name + " (" + e + ")");
                done = part;
            }
            finished.addLast(new Finished(done, size, System.currentTimeMillis()));
            trim();
        }
    }
}
