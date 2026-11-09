package com.rajozost.anticheat.core.check.wall;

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
 *
 * <p>Ghosts: a plugin may send a client blocks the world does not hold (a combat-tag glass wall at spawn sent with
 * {@code Player.sendBlockChange}). Every block state sent is queued with its position; the main thread compares it
 * with the world in {@link #reconcile} and keeps the positions whose sent state differs, until a later packet sends
 * the world's state again or chunk data replaces the section. A ghost is never {@link #stable}, however long ago it
 * was sent: the client collides with (or walks through) a block the server cannot see.
 */
public final class BlockSync {

    /** Changes this recent never count as settled, whatever the client acknowledged. */
    public static final long WINDOW_NANOS = 3_000_000_000L;
    static final int PRUNE_AT = 4096;
    static final int MAX_BLOCKS = 16384;
    /** Queued events (two longs each) between two reconciles; beyond it the ghosts are unknown until a new world. */
    static final int MAX_QUEUE = 1 << 14;
    /** Ghosts kept; beyond it the ghosts are unknown until a new world. */
    static final int MAX_GHOSTS = 16384;

    /** The state the server's world holds at a block, {@code id << 4 | data} as 1.8 sends it; main thread. */
    public interface WorldStates {
        /** {@code id << 4 | data}, or -1 if the chunk is not loaded. */
        int state(int x, int y, int z);
    }

    private static final long EVENT_BLOCK = 0;
    private static final long EVENT_CHUNK = 1;
    private static final long EVENT_CLEAR = 2;
    private static final int ALL_SECTIONS = 0xFFFF;

    // Chunk key -> {sequence, time} of the last chunk data for it (the full chunk that loaded it, or sections since).
    private final Map<Long, long[]> chunks = new HashMap<>();
    // Block key -> {sequence, time} of the last change sent or dug.
    private final Map<Long, long[]> blocks = new HashMap<>();
    private int changesSincePrune;
    private boolean overflowed;
    private long overflowSequence;
    private long overflowNanos;
    // Network thread -> main thread: {kind << 32 | state or section mask, block or chunk key} per event.
    private long[] queue = new long[64];
    private long[] draining = new long[64];
    private int queued;
    private boolean queueOverflowed;
    // Main thread only: block key -> state sent that the world did not hold at the reconcile.
    private final Map<Long, Integer> ghosts = new HashMap<>();
    private volatile boolean ghostsLost;

    /** A full chunk (ground-up with sections) was written: the client replaces whatever it had there. */
    public synchronized void chunkLoaded(int chunkX, int chunkZ, long sequence, long nanos) {
        chunks.put(chunkKey(chunkX, chunkZ), new long[]{sequence, nanos});
        enqueue(EVENT_CHUNK << 32 | ALL_SECTIONS, chunkKey(chunkX, chunkZ));
    }

    /** Chunk sections were written for a chunk the client may already have (many changes in one section). */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, long sequence, long nanos) {
        chunkUpdated(chunkX, chunkZ, ALL_SECTIONS, sequence, nanos);
    }

    /** As {@link #chunkUpdated(int, int, long, long)}; {@code sections} is the packet's mask of 16-high sections. */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, int sections, long sequence, long nanos) {
        enqueue(EVENT_CHUNK << 32 | (sections & ALL_SECTIONS), chunkKey(chunkX, chunkZ));
        long[] c = chunks.get(chunkKey(chunkX, chunkZ));
        if (c != null) {
            c[0] = sequence;
            c[1] = nanos;
        }
    }

    /** The client drops the chunk (1.8: a ground-up chunk packet without sections). */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        chunks.remove(chunkKey(chunkX, chunkZ));
        enqueue(EVENT_CHUNK << 32 | ALL_SECTIONS, chunkKey(chunkX, chunkZ));
    }

    /**
     * A block change carrying the state {@code state} ({@code id << 4 | data}) was written: as {@link #blockChanged},
     * and queued for {@link #reconcile}.
     */
    public synchronized void blockSent(int x, int y, int z, int state, long sequence, long nanos, long ackedNow) {
        enqueue(EVENT_BLOCK << 32 | (state & 0xFFFFFFFFL), blockKey(x, y, z));
        blockChanged(x, y, z, sequence, nanos, ackedNow);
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
        queued = 0;
        queueOverflowed = false;
        enqueue(EVENT_CLEAR << 32, 0L);
    }

    /**
     * Main thread: compares the block states sent since the last call with {@code world} and keeps those it does not
     * hold as ghosts. Allocation-free once the buffers have grown to the busiest tick.
     */
    public void reconcile(WorldStates world) {
        long[] events;
        int n;
        boolean lost;
        synchronized (this) {
            if (queued == 0 && !queueOverflowed) {
                return;
            }
            events = queue;
            queue = draining;
            draining = events;
            n = queued;
            queued = 0;
            lost = queueOverflowed;
            queueOverflowed = false;
        }
        if (lost) {
            ghosts.clear();
            ghostsLost = true;
        }
        for (int i = 0; i < n; i += 2) {
            long head = events[i];
            long key = events[i + 1];
            long kind = head >>> 32;
            if (kind == EVENT_CLEAR) {
                ghosts.clear();
                ghostsLost = false;
            } else if (kind == EVENT_CHUNK) {
                if (!ghosts.isEmpty()) {
                    dropGhosts(key, (int) head & ALL_SECTIONS);
                }
            } else {
                int x = (int) (key >> 38);
                int y = (int) (key << 26 >> 52);
                int z = (int) (key << 38 >> 38);
                int sent = (int) head;
                if (world.state(x, y, z) == sent) {
                    ghosts.remove(key);
                } else if (ghosts.size() < MAX_GHOSTS) {
                    ghosts.put(key, sent);
                } else {
                    ghosts.clear();
                    ghostsLost = true;
                }
            }
        }
    }

    /** Main thread: the client was sent a state for this block that the world did not hold. */
    public boolean ghost(int x, int y, int z) {
        return ghostsLost || (!ghosts.isEmpty() && ghosts.containsKey(blockKey(x, y, z)));
    }

    int ghostCount() {
        return ghosts.size();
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
        if (ghost(x, y, z)) {
            return false;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        return b == null || (b[0] < ackedSequence && now - b[1] >= WINDOW_NANOS);
    }

    synchronized int trackedBlocks() {
        return blocks.size();
    }

    private void enqueue(long head, long key) {
        if (queueOverflowed) {
            return;
        }
        if (queued + 2 > queue.length) {
            if (queue.length >= 2 * MAX_QUEUE) {
                queueOverflowed = true;
                queued = 0;
                return;
            }
            queue = java.util.Arrays.copyOf(queue, queue.length * 2);
        }
        queue[queued++] = head;
        queue[queued++] = key;
    }

    /** Chunk data replaced these sections on the client: its ghosts there are gone. */
    private void dropGhosts(long chunkKey, int sections) {
        int chunkX = (int) (chunkKey >> 32);
        int chunkZ = (int) chunkKey;
        for (Iterator<Long> it = ghosts.keySet().iterator(); it.hasNext(); ) {
            long key = it.next();
            int x = (int) (key >> 38);
            int y = (int) (key << 26 >> 52);
            int z = (int) (key << 38 >> 38);
            if (x >> 4 == chunkX && z >> 4 == chunkZ && (sections & (1 << (y >> 4))) != 0) {
                it.remove();
            }
        }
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
