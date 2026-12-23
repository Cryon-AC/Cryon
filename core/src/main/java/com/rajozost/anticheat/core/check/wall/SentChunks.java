package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/** The chunk data and unloads one client was sent, by {@link BlockSync}'s lock. */
final class SentChunks {
    // Chunk key -> {sequence, time} of the last chunk data for it (the full chunk that loaded it, or sections since).
    private final LongObjectMap<long[]> chunks = new LongObjectMap<>();
    // Chunk key -> sequence of the unload written for it, while the client may not have handled it.
    private final LongObjectMap<long[]> unloads = new LongObjectMap<>();
    private final long[][] spareChunks = new long[64][];
    private int spareChunkCount;
    private long[] chunkScratch = new long[64];
    /**
     * The sequence of the last new client world ({@link BlockSync#clear(long)}): once the client has answered past it,
     * a column with no chunk data since and no unload in flight is empty on the client. {@link Long#MAX_VALUE} while
     * that is not known (the platform does not follow this client's chunks).
     */
    private long clearSequence = Long.MAX_VALUE;

    /** A full chunk was written. */
    void loaded(int chunkX, int chunkZ, long sequence, long nanos) {
        long key = BlockKeys.chunk(chunkX, chunkZ);
        release(unloads.isEmpty() ? null : unloads.remove(key));
        long[] c = chunks.get(key);
        if (c == null) {
            c = newChunk();
            chunks.put(key, c);
        }
        c[0] = sequence;
        c[1] = nanos;
    }

    /** Chunk sections were written. */
    void updated(int chunkX, int chunkZ, long sequence, long nanos) {
        long[] c = chunks.get(BlockKeys.chunk(chunkX, chunkZ));
        if (c != null) {
            c[0] = sequence;
            c[1] = nanos;
        }
    }

    void unloaded(int chunkX, int chunkZ) {
        long key = BlockKeys.chunk(chunkX, chunkZ);
        release(chunks.remove(key));
        release(unloads.isEmpty() ? null : unloads.remove(key));
    }

    /** As {@link #unloaded(int, int)}, and keeps the unload until the client has handled it. */
    void unloaded(int chunkX, int chunkZ, long sequence, long ackedNow) {
        unloaded(chunkX, chunkZ);
        if (clearSequence == Long.MAX_VALUE) {
            return;
        }
        if (unloads.size() >= BlockSync.MAX_UNLOADS) {
            pruneUnloads(ackedNow);
            if (unloads.size() >= BlockSync.MAX_UNLOADS) {
                // The client answers nothing: whatever it still has is not known.
                clearSequence = Long.MAX_VALUE;
                clearUnloads();
                return;
            }
        }
        long[] u = newChunk();
        u[0] = sequence;
        u[1] = 0L;
        unloads.put(BlockKeys.chunk(chunkX, chunkZ), u);
    }

    /** The client had handled the column's chunk data. */
    boolean has(int x, int z, long ackedSequence) {
        long[] c = chunks.get(BlockKeys.chunk(x >> 4, z >> 4));
        return c != null && c[0] < ackedSequence;
    }

    /** ... and for a while ({@link BlockSync#WINDOW_NANOS}). */
    boolean settled(int x, int z, long ackedSequence, long now) {
        long[] c = chunks.get(BlockKeys.chunk(x >> 4, z >> 4));
        return c != null && c[0] < ackedSequence && now - c[1] >= BlockSync.WINDOW_NANOS;
    }

    /** The column's chunk data was written before {@code sequence}, or with it if {@code same}. */
    boolean sentBefore(int x, int z, long sequence, boolean same) {
        long[] c = chunks.get(BlockKeys.chunk(x >> 4, z >> 4));
        return c != null && (c[0] < sequence || same && c[0] == sequence);
    }

    int column(int x, int z, long ackedSequence) {
        long key = BlockKeys.chunk(x >> 4, z >> 4);
        long[] c = chunks.get(key);
        if (c != null) {
            return c[0] < ackedSequence ? BlockSync.COLUMN_LOADED : BlockSync.COLUMN_UNKNOWN;
        }
        if (clearSequence == Long.MAX_VALUE || clearSequence >= ackedSequence) {
            return BlockSync.COLUMN_UNKNOWN;
        }
        long[] u = unloads.isEmpty() ? null : unloads.get(key);
        return u == null || u[0] < ackedSequence ? BlockSync.COLUMN_EMPTY : BlockSync.COLUMN_UNKNOWN;
    }

    void trace(ConnectionEvents w, long nanos, long ackedSequence) {
        w.traceChunk(nanos, clearSequence == Long.MAX_VALUE ? ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED
                : answered(ConnectionEvents.CHUNK_NEW_WORLD, clearSequence, ackedSequence), 0, 0);
        traceColumns(w, nanos, ackedSequence, chunks, ConnectionEvents.CHUNK_LOAD);
        traceColumns(w, nanos, ackedSequence, unloads, ConnectionEvents.CHUNK_UNLOAD);
    }

    private static void traceColumns(ConnectionEvents w, long nanos, long acked, LongObjectMap<long[]> map,
            int kind) {
        long[] zero = map.zeroValue();
        if (zero != null) {
            w.traceChunk(nanos, answered(kind, zero[0], acked), 0, 0);
        }
        for (int i = 0, cap = map.capacity(); i < cap; i++) {
            long[] c = map.valueAt(i);
            if (c != null) {
                long key = map.keyAt(i);
                w.traceChunk(nanos, answered(kind, c[0], acked), (int) (key >> 32), (int) key);
            }
        }
    }

    private static int answered(int kind, long sequence, long acked) {
        return sequence < acked ? kind | ConnectionEvents.CHUNK_ANSWERED : kind;
    }

    private void pruneUnloads(long ackedNow) {
        int n = 0;
        long[] zero = unloads.zeroValue();
        if (zero != null && zero[0] < ackedNow) {
            chunkScratch[n++] = 0L;
        }
        for (int i = 0, cap = unloads.capacity(); i < cap; i++) {
            long[] u = unloads.valueAt(i);
            if (u != null && u[0] < ackedNow) {
                if (n == chunkScratch.length) {
                    chunkScratch = Arrays.copyOf(chunkScratch, n * 2);
                }
                chunkScratch[n++] = unloads.keyAt(i);
            }
        }
        for (int i = 0; i < n; i++) {
            release(unloads.remove(chunkScratch[i]));
        }
    }

    private void clearUnloads() {
        long[] zero = unloads.zeroValue();
        release(zero);
        for (int i = 0, cap = unloads.capacity(); i < cap && spareChunkCount < spareChunks.length; i++) {
            release(unloads.valueAt(i));
        }
        unloads.clear();
    }

    /** A new client world ({@link BlockSync#clear(long)}). */
    void clear(long sequence) {
        clearSequence = sequence;
        clearUnloads();
        chunks.clear();
    }

    /** False, and nothing changes, if the world is already followed. */
    boolean followJoin(long sequence) {
        if (clearSequence != Long.MAX_VALUE) {
            return false;
        }
        clearSequence = sequence;
        return true;
    }

    private long[] newChunk() {
        return spareChunkCount > 0 ? spareChunks[--spareChunkCount] : new long[2];
    }

    private void release(long[] c) {
        if (c != null && spareChunkCount < spareChunks.length) {
            spareChunks[spareChunkCount++] = c;
        }
    }
}
