package com.rajozost.anticheat.replay;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * Growable bytes in fixed chunks: growing copies nothing and wastes at most one chunk, where a doubling array wastes up
 * to half. The chunks come from a pool that several of these share, so what one lets go in {@link #reset} the next one
 * uses. After warm-up writing allocates nothing. Not thread-safe.
 */
final class ChunkBytes extends OutputStream {

    static final int CHUNK = 8 * 1024;

    private final ArrayDeque<byte[]> pool;
    private final ArrayList<byte[]> chunks = new ArrayList<>();
    private byte[] last;
    /** Bytes used of {@link #last}. */
    private int used = CHUNK;

    ChunkBytes(ArrayDeque<byte[]> pool) {
        this.pool = pool;
    }

    @Override
    public void write(int b) {
        if (used == CHUNK) {
            next();
        }
        last[used++] = (byte) b;
    }

    @Override
    public void write(byte[] b, int off, int len) {
        while (len > 0) {
            if (used == CHUNK) {
                next();
            }
            int n = Math.min(len, CHUNK - used);
            System.arraycopy(b, off, last, used, n);
            used += n;
            off += n;
            len -= n;
        }
    }

    private void next() {
        byte[] c = pool.pollLast();
        last = c == null ? new byte[CHUNK] : c;
        chunks.add(last);
        used = 0;
    }

    int size() {
        return chunks.size() * CHUNK - (CHUNK - used);
    }

    /** Empties it; its chunks go back to the pool. */
    void reset() {
        for (int i = 0; i < chunks.size(); i++) {
            pool.addLast(chunks.get(i));
        }
        chunks.clear();
        last = null;
        used = CHUNK;
    }

    /** The bytes from {@code from} on, into {@code dst} at {@code at}. */
    void copyTo(int from, byte[] dst, int at) {
        int size = size();
        while (from < size) {
            int in = from % CHUNK;
            int n = Math.min(CHUNK - in, size - from);
            System.arraycopy(chunks.get(from / CHUNK), in, dst, at, n);
            from += n;
            at += n;
        }
    }

    /** The bytes from {@code from} on, into {@code out}. */
    void copyTo(int from, OutputStream out) throws IOException {
        int size = size();
        while (from < size) {
            int in = from % CHUNK;
            int n = Math.min(CHUNK - in, size - from);
            out.write(chunks.get(from / CHUNK), in, n);
            from += n;
        }
    }
}
