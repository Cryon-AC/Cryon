package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingStoreTest {

    private static final long DAY = 24L * 3600L * 1000L;

    @TempDir
    File data;
    private final List<String> warnings = new ArrayList<>();

    private RecordingStore store(File dir) {
        return new RecordingStore(dir, warnings::add);
    }

    /** Incompressible, so a file is as large as what was written. */
    private static byte[] record(RecordingStore store, String name, int chunks, long seed) {
        Traces.Trace t = store.open(name);
        Random random = new Random(seed);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int i = 0; i < chunks; i++) {
            byte[] c = t.chunk();
            random.nextBytes(c);
            int n = i == chunks - 1 ? c.length / 2 : c.length;
            all.write(c, 0, n);
            t.write(c, n);
        }
        t.end();
        return all.toByteArray();
    }

    private static File old(File dir, String name, int size, long age) throws Exception {
        File f = new File(dir, name);
        Files.write(f.toPath(), new byte[size]);
        assertTrue(f.setLastModified(System.currentTimeMillis() - age));
        return f;
    }

    @Test
    void aFileIsOrdinaryGzip() throws Exception {
        File dir = new File(data, "recordings");
        RecordingStore store = store(dir);
        byte[] written = record(store, "player-0a0b0c0d", 5, 1L);
        store.close(10);
        File[] files = dir.listFiles();
        assertEquals(1, files.length);
        assertTrue(files[0].getName().matches("\\d{8}-\\d{6}-\\d{3}_player-0a0b0c0d\\.actrace\\.gz"), files[0].getName());
        ByteArrayOutputStream read = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(Files.newInputStream(files[0].toPath()))) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                read.write(buf, 0, n);
            }
        }
        assertArrayEquals(written, read.toByteArray());
        assertEquals(files[0].length(), store.bytes());
        assertEquals(new ArrayList<String>(), warnings);
    }

    @Test
    void theOldestFilesMakeRoomForNewOnes() throws Exception {
        String[] names = {"20260101-000000-000_a.actrace.gz", "20260102-000000-000_b.actrace.gz",
                "20260103-000000-000_c.actrace.gz.part"};
        for (String n : names) {
            old(data, n, 100_000, DAY);
        }
        File other = old(data, "notes.txt", 100_000, 100 * DAY);
        RecordingStore store = store(data);
        store.limits(300_000L, 0L);
        record(store, "d", 4, 2L);
        store.close(10);
        assertFalse(new File(data, names[0]).exists());
        assertFalse(new File(data, names[1]).exists());
        assertTrue(new File(data, "20260103-000000-000_c.actrace.gz").exists(), "a crash's file is finished and kept");
        assertTrue(other.exists(), "nothing else is touched");
        assertTrue(store.bytes() <= 300_000L, "bytes " + store.bytes());
        assertEquals(2, store.count());
    }

    @Test
    void neverUsedItStartsNoThread() {
        RecordingStore store = store(new File(data, "recordings"));
        store.limits(1L << 30, DAY);
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("Cryon-recordings")
                && t.isAlive()), "a thread without a recording");
        store.close(1);
        assertFalse(new File(data, "recordings").exists());
    }

    @Test
    void filesThatAreTooOldGo() throws Exception {
        File old = old(data, "20260101-000000-000_a.actrace.gz", 10, 15 * DAY);
        File newer = old(data, "20260102-000000-000_b.actrace.gz", 10, 13 * DAY);
        RecordingStore store = store(data);
        store.limits(1L << 30, 14 * DAY);
        store.close(10);
        assertFalse(old.exists());
        assertTrue(newer.exists());
    }

    @Test
    void openFilesAloneNeverPassTheLimit() throws Exception {
        RecordingStore store = store(data);
        long limit = 10L * RecordingStore.CHUNK;
        store.limits(limit, 0L);
        Traces.Trace t = store.open("a");
        Random random = new Random(3L);
        int written = 0;
        for (long until = System.nanoTime() + 20_000_000_000L; System.nanoTime() < until; ) {
            byte[] c = t.chunk();
            if (c == null) {
                break;
            }
            random.nextBytes(c);
            t.write(c, c.length);
            written++;
            while (store.bytes() < written * (long) RecordingStore.CHUNK && !store.full()) {
                Thread.sleep(1L);
            }
        }
        assertTrue(store.full());
        assertNull(t.chunk(), "no room");
        t.end();
        store.close(10);
        assertTrue(store.bytes() <= limit, "ended, the file makes room itself: " + store.bytes());
        assertEquals(0, Arrays.stream(data.listFiles()).filter(f -> f.length() > limit).count());
    }

    /** The chunks that wait for the disk count too: with a slow one, up to 8 MB used to be written past the limit. */
    @Test
    void chunksThatWaitNeverPassTheLimit() throws Exception {
        RecordingStore store = store(data);
        long limit = 10L * RecordingStore.CHUNK;
        store.limits(limit, 0L);
        Traces.Trace t = store.open("a");
        List<byte[]> chunks = new ArrayList<>();
        Random random = new Random(4L);
        for (int i = 0; i < 100; i++) {
            byte[] c = new byte[RecordingStore.CHUNK];
            random.nextBytes(c);
            chunks.add(c);
        }
        for (byte[] c : chunks) {
            t.write(c, c.length);
        }
        long most = 0L;
        for (long until = System.nanoTime() + 20_000_000_000L; !store.full() && System.nanoTime() < until; ) {
            most = Math.max(most, store.bytes());
        }
        Thread.sleep(200L);
        assertTrue(Math.max(most, store.bytes()) <= limit, "bytes " + most + ", " + store.bytes());
        store.close(10);
    }

    /** A long session on a disk that something else fills: nobody has to join or leave for it to be seen. */
    @Test
    void aDiskThatFillsPausesTheOpenFiles() throws Exception {
        long[] free = {2L << 30};
        RecordingStore store = new RecordingStore(data, warnings::add, () -> free[0]);
        store.limits(1L << 30, 0L);
        Traces.Trace t = store.open("a");
        free[0] = 1L << 29;
        Random random = new Random(5L);
        int written = 0;
        for (byte[] c; (c = t.chunk()) != null && written < 2 * RecordingStore.LOOK_BYTES / RecordingStore.CHUNK; written++) {
            random.nextBytes(c);
            t.write(c, c.length);
            while (store.bytes() < written * (long) RecordingStore.CHUNK && !store.full()) {
                Thread.sleep(1L);
            }
        }
        assertTrue(store.full(), "after " + written + " chunks");
        t.end();
        free[0] = 2L << 30;
        store.open("b");
        store.close(10);
        assertFalse(store.full(), "goes on when there is room");
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void onePlayersFilesAreDeleted() {
        File dir = new File(data, "recordings");
        RecordingStore store = store(dir);
        record(store, "player-1", 2, 1L);
        record(store, "player-10", 2, 2L);
        store.delete("player-1");
        store.close(10);
        String[] left = dir.list();
        assertEquals(1, left.length);
        assertTrue(left[0].contains("_player-10."), left[0]);
        assertEquals(1, store.count());
        assertEquals(new File(dir, left[0]).length(), store.bytes());
    }
}
