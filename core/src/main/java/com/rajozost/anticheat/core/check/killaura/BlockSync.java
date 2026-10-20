package com.rajozost.anticheat.core.check.killaura;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * What one client was sent about blocks, so the platform's {@link BlockView} can tell whether a block was certainly on
 * the client's screen when it attacked. A packet's sequence is {@code LatencyTracker.sentSequence()} when it was
 * written: the client has processed it once it answered a later transaction, i.e. once its acknowledged sequence is
 * greater. A block is {@link #stable} for an attack only if its chunk had been delivered before the client's last
 * answered transaction at the attack, and neither the chunk nor the block was sent again, changed or dug since then
 * or within the last {@link #WINDOW_NANOS}.
 *
 * <p>Written on the connection's network thread, read on the server's main thread: every method is synchronized.
 * Records the client has processed and that are older than the window are pruned as the block map grows; if it still
 * outgrows {@link #MAX_BLOCKS}, it is cleared and every block counts as changed until the client has caught up.
 */
public final class BlockSync {

    /** Changes this recent never count as settled, whatever the client acknowledged. */
    public static final long WINDOW_NANOS = 3_000_000_000L;
    static final int PRUNE_AT = 4096;
    static final int MAX_BLOCKS = 16384;

    // Chunk key -> {sequence, time} of the last chunk data for it (the full chunk that loaded it, or sections since).
    private final Map<Long, long[]> chunks = new HashMap<>();
    // Block key -> {sequence, time} of the last change sent or dug.
    private final Map<Long, long[]> blocks = new HashMap<>();
    private int changesSincePrune;
    private boolean overflowed;
    private long overflowSequence;
    private long overflowNanos;

    /** A full chunk (ground-up with sections) was written: the client replaces whatever it had there. */
    public synchronized void chunkLoaded(int chunkX, int chunkZ, long sequence, long nanos) {
        chunks.put(chunkKey(chunkX, chunkZ), new long[]{sequence, nanos});
    }

    /** Chunk sections were written for a chunk the client may already have (many changes in one section). */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, long sequence, long nanos) {
        long[] c = chunks.get(chunkKey(chunkX, chunkZ));
        if (c != null) {
            c[0] = sequence;
            c[1] = nanos;
        }
    }

    /** The client drops the chunk (1.8: a ground-up chunk packet without sections). */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        chunks.remove(chunkKey(chunkX, chunkZ));
    }

    /**
     * A block change was written ({@code sequence} the current sent sequence) or the client dug at the block (it
     * predicts the result itself). {@code ackedNow} is the client's current acknowledged sequence, for pruning.
     */
    public synchronized void blockChanged(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        long key = blockKey(x, y, z);
        long[] b = blocks.get(key);
        if (b == null) {
            blocks.put(key, new long[]{sequence, nanos});
        } else {
            b[0] = Math.max(b[0], sequence);
            b[1] = nanos;
        }
        if (blocks.size() >= PRUNE_AT && ++changesSincePrune >= PRUNE_AT / 4) {
            changesSincePrune = 0;
            prune(ackedNow, nanos);
            if (blocks.size() > MAX_BLOCKS) {
                blocks.clear();
                overflowed = true;
                overflowSequence = sequence;
                overflowNanos = nanos;
            }
        }
    }

    /** The client created a new world (join, respawn, world change): it has no chunks until they are sent again. */
    public synchronized void clear() {
        chunks.clear();
        blocks.clear();
        overflowed = false;
        changesSincePrune = 0;
    }

    /**
     * True if the block's state on the client at an attack with acknowledged sequence {@code ackedSequence} was
     * certainly the one the server's world holds at {@code now}, as far as packets tell (the platform must still rule
     * out changes it made but has not sent yet).
     */
    public synchronized boolean stable(int x, int y, int z, long ackedSequence, long now) {
        long[] c = chunks.get(chunkKey(x >> 4, z >> 4));
        if (c == null || c[0] >= ackedSequence || now - c[1] < WINDOW_NANOS) {
            return false;
        }
        if (overflowed && (overflowSequence >= ackedSequence || now - overflowNanos < WINDOW_NANOS)) {
            return false;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        return b == null || (b[0] < ackedSequence && now - b[1] >= WINDOW_NANOS);
    }

    synchronized int trackedBlocks() {
        return blocks.size();
    }

    private void prune(long ackedNow, long now) {
        for (Iterator<long[]> it = blocks.values().iterator(); it.hasNext(); ) {
            long[] b = it.next();
            if (b[0] < ackedNow && now - b[1] >= WINDOW_NANOS) {
                it.remove();
            }
        }
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /** Minecraft's packed block position: 26 bits x, 12 bits y, 26 bits z. */
    private static long blockKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }
}
