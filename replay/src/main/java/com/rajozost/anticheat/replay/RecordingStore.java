package com.rajozost.anticheat.replay;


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
import java.util.function.LongSupplier;

/**
 * The files of the constant recording, {@code <time>_<pseudonym>.actrace.gz}: the network threads hand over filled
 * chunks, one background thread compresses and writes them and keeps the folder under its limits, oldest files first.
 * At most {@link #MAX_WAITING} chunks wait for a slow disk; beyond that, and while the folder or the disk is full, there
 * is no room and the recorders pause.
 */
public final class RecordingStore {

    public static final String SUFFIX = ".actrace.gz";
    /** Added to a file that is still being written. */
    static final String OPEN = ".part";
    static final int CHUNK = 32 * 1024;
    private static final int MAX_WAITING = 256;
    /** The server's own files need room too: nothing is written while the disk has less than this left. */
    private static final long MIN_FREE_BYTES = 1L << 30;
    /** How much is written between two looks at the free disk space. */
    static final long LOOK_BYTES = 16L << 20;

    private final File dir;
    private final Consumer<String> warn;
    private final LongSupplier freeBytes;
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
    private long sinceLook;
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

    public RecordingStore(File dir, Consumer<String> warn) {
        this(dir, warn, dir::getUsableSpace);
    }

    /** {@code freeBytes}: what the disk has left, 0 when the system does not say. */
    RecordingStore(File dir, Consumer<String> warn, LongSupplier freeBytes) {
        this.dir = dir;
        this.freeBytes = freeBytes;
        this.warn = warn;
        // Unbounded, but it never holds more than MAX_WAITING chunks and the ends of the open files.
        this.worker = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                RecordingStore::thread, (task, e) -> { });
        worker.allowCoreThreadTimeOut(true);
    }

    private static Thread thread(Runnable work) {
        Thread t = new Thread(work, "Cryon-recordings");
        t.setDaemon(true);
        return t;
    }

    public void limits(long maxBytes, long maxAgeMillis) {
        this.maxBytes = maxBytes;
        this.maxAgeMillis = maxAgeMillis;
        // Off and never used: not even the thread is started.
        if (dir.isDirectory()) {
            worker.execute(this::trim);
        }
    }

    public File dir() {
        return dir;
    }

    /** Any thread: what the folder holds now. */
    public long bytes() {
        return bytes;
    }

    /** Any thread: finished files. */
    public int count() {
        return count;
    }

    /** Any thread: nothing is written now, the folder or the disk is full. */
    public boolean full() {
        return full;
    }

    /** Network thread: a new recording of {@code pseudonym}, or null while there is no room. */
    public ContinuousRecorder.Trace open(String pseudonym) {
        // Also deletes what has become too old, and finds out whether there is room again.
        worker.execute(this::trim);
        return full ? null : new Recording(pseudonym, System.currentTimeMillis());
    }

    /** Any thread: deletes what has become too old. */
    public void tidy() {
        if (dir.isDirectory()) {
            worker.execute(this::trim);
        }
    }

    /** Any thread: deletes every file of {@code pseudonym} that has ended before this call. */
    public void delete(String pseudonym) {
        worker.execute(() -> {
            trim();
            finished.removeIf(f -> f.file.getName().contains("_" + pseudonym + ".") && deleted(f));
            count = finished.size();
        });
    }

    /** Writes what is waiting, for at most {@code seconds}. */
    public void close(int seconds) {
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
     * Deletes the oldest finished files while there is no room for one more chunk or they are too old. The first call finds
     * the files of earlier runs.
     */
    private void trim() {
        if (!scanned) {
            scan();
        }
        long oldest = maxAgeMillis <= 0L ? Long.MIN_VALUE : System.currentTimeMillis() - maxAgeMillis;
        boolean stuck = false;
        while (!stuck && !finished.isEmpty() && (noRoom() || finished.peekFirst().ended < oldest)) {
            stuck = !deleted(finished.peekFirst());
            if (!stuck) {
                finished.removeFirst();
            }
        }
        count = finished.size();
        sinceLook = 0L;
        long free = freeBytes.getAsLong();
        boolean low = free > 0L && free < MIN_FREE_BYTES;
        if (low) {
            warn("less than 1 GB free on the disk; recording pauses until there is more");
        }
        full = low || noRoom();
    }

    /** False if it is open in another program (Windows): tried again at the next trim. */
    private boolean deleted(Finished f) {
        try {
            Files.deleteIfExists(f.file.toPath());
            bytes -= f.size;
            return true;
        } catch (IOException e) {
            warn("cannot delete " + f.file.getName() + " (" + e + ")");
            return false;
        }
    }

    /** Another chunk (one that does not compress grows by a few bytes) could pass the limit. */
    private boolean noRoom() {
        return bytes > maxBytes - CHUNK - 64L;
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
                // Chunks that waited while the room ran out: the file ends before the first of them.
                failed |= full;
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
                sinceLook += n;
                if (noRoom() || sinceLook >= LOOK_BYTES) {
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
