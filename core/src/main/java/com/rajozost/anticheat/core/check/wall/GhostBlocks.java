package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/**
 * The blocks one client was sent that the world does not hold. The network thread queues every state sent, by
 * {@link BlockSync}'s lock; the main thread compares them with the world and keeps the ones that differ.
 */
final class GhostBlocks {
    /**
     * Queued events (two longs each) between two reconciles; beyond it the 16-block sections of the events that did not
     * fit count as ghosts until chunk data replaces them.
     */
    static final int MAX_QUEUE = 1 << 14;
    /** Ghosts kept; beyond it the new ghost's section counts as a ghost until chunk data replaces it. */
    static final int MAX_GHOSTS = 16384;
    /** Sections lost that way; beyond it every block is a ghost until a new world. */
    static final int MAX_LOST_SECTIONS = 4096;
    private static final long EVENT_BLOCK = 0;
    private static final long EVENT_CHUNK = 1;
    private static final long EVENT_CLEAR = 2;
    static final int ALL_SECTIONS = 0xFFFF;

    // Network thread -> main thread: {kind << 32 | state or section mask, block or chunk key} per event.
    private long[] queue = new long[64];
    private long[] draining = new long[64];
    private int queued;
    private boolean queueOverflowed;
    // Network thread: sections of block events the full queue could not hold, for the next reconcile.
    private long[] lostPending = new long[16];
    private long[] lostDraining = new long[16];
    private int lostQueued;
    private final LongIntMap lostPendingSet = new LongIntMap();

    // Main thread: what the last take() took.
    private int taken;
    private boolean takenOverflowed;
    private int takenLost;
    // Main thread only: block key -> state sent that the world did not hold at the reconcile.
    private final LongObjectMap<Boolean> ghosts = new LongObjectMap<>();
    /** {@link #dropGhosts}' keys to remove (main thread). */
    private long[] ghostScratch = new long[64];
    private volatile boolean ghostsLost;
    // Main thread only: 16-block sections whose ghosts are not known (value 1; 0 once chunk data replaced them).
    private final LongIntMap lostGhosts = new LongIntMap();
    private int lostCount;

    void blockSent(long key, int state) {
        enqueue(EVENT_BLOCK << 32 | (state & 0xFFFFFFFFL), key);
    }

    /** {@code sections}: the packet's mask of 16-high sections. */
    void chunkSent(int chunkX, int chunkZ, int sections) {
        enqueue(EVENT_CHUNK << 32 | (sections & ALL_SECTIONS), BlockKeys.chunk(chunkX, chunkZ));
    }

    /** A new world: nothing sent before it matters. */
    void clear() {
        queued = 0;
        queueOverflowed = false;
        lostQueued = 0;
        lostPendingSet.clear();
        enqueue(EVENT_CLEAR << 32, 0L);
    }

    private void enqueue(long head, long key) {
        if (queueOverflowed) {
            return;
        }
        if (queued + 2 > queue.length) {
            if (queue.length >= 2 * MAX_QUEUE) {
                // Only the sections of what does not fit are lost (a dropped chunk event only keeps ghosts longer).
                if (head >>> 32 == EVENT_BLOCK) {
                    if (lostQueued == lostPending.length) {
                        if (lostQueued >= MAX_LOST_SECTIONS) {
                            queueOverflowed = true;
                            queued = 0;
                            lostQueued = 0;
                            lostPendingSet.clear();
                            return;
                        }
                        lostPending = Arrays.copyOf(lostPending, lostQueued * 2);
                    }
                    long section = BlockKeys.section(key);
                    if (lostPendingSet.put(section, 1, 0) == 0) {
                        lostPending[lostQueued++] = section;
                    }
                }
                return;
            }
            queue = Arrays.copyOf(queue, queue.length * 2);
        }
        queue[queued++] = head;
        queue[queued++] = key;
    }

    /** Main thread, with the lock: takes the queued events for {@link #compare}; false if there are none. */
    boolean take() {
        if (queued == 0 && !queueOverflowed && lostQueued == 0) {
            return false;
        }
        long[] events = queue;
        queue = draining;
        draining = events;
        taken = queued;
        queued = 0;
        takenOverflowed = queueOverflowed;
        queueOverflowed = false;
        long[] sections = lostPending;
        lostPending = lostDraining;
        lostDraining = sections;
        takenLost = lostQueued;
        lostQueued = 0;
        if (takenLost > 0) {
            lostPendingSet.clear();
        }
        return true;
    }

    /** Main thread, without the lock: keeps the states that {@code world} does not hold. */
    void compare(BlockSync.WorldStates world) {
        if (takenOverflowed) {
            forget(true);
        }
        for (int i = 0; i < taken; i += 2) {
            long head = draining[i];
            long key = draining[i + 1];
            long kind = head >>> 32;
            if (kind == EVENT_CLEAR) {
                forget(false);
            } else if (kind == EVENT_CHUNK) {
                if (!ghosts.isEmpty()) {
                    dropGhosts(key, (int) head & ALL_SECTIONS);
                }
                if (lostCount > 0) {
                    dropLost(key, (int) head & ALL_SECTIONS);
                }
            } else if (world.state(BlockKeys.x(key), BlockKeys.y(key), BlockKeys.z(key)) == (int) head) {
                ghosts.remove(key);
            } else if (ghosts.size() < MAX_GHOSTS) {
                ghosts.put(key, Boolean.TRUE);
            } else {
                loseSection(BlockKeys.section(key));
            }
        }
        // After the events that fit: their sections may hold anything until chunk data replaces them.
        for (int i = 0; i < takenLost; i++) {
            loseSection(lostDraining[i]);
        }
    }

    /** No block is known as a ghost; {@code all}: every block may be one. */
    private void forget(boolean all) {
        ghosts.clear();
        lostGhosts.clear();
        lostCount = 0;
        ghostsLost = all;
    }

    private void loseSection(long section) {
        if (ghostsLost || lostGhosts.get(section, 0) != 0) {
            return;
        }
        if (lostCount >= MAX_LOST_SECTIONS) {
            forget(true);
            return;
        }
        lostGhosts.put(section, 1, 0);
        lostCount++;
    }

    /** Chunk data replaced these sections on the client: what was lost there is known again. */
    private void dropLost(long chunkKey, int sections) {
        int chunkX = (int) (chunkKey >> 32);
        int chunkZ = (int) chunkKey;
        for (int sy = 0; sy < 16; sy++) {
            if ((sections & (1 << sy)) == 0) {
                continue;
            }
            long section = BlockKeys.block(chunkX, sy, chunkZ);
            if (lostGhosts.get(section, 0) != 0) {
                lostGhosts.put(section, 0, 0);
                lostCount--;
            }
        }
        if (lostCount == 0) {
            lostGhosts.clear();
        }
    }

    /** Chunk data replaced these sections on the client: its ghosts there are gone. */
    private void dropGhosts(long chunkKey, int sections) {
        int chunkX = (int) (chunkKey >> 32);
        int chunkZ = (int) chunkKey;
        int n = 0;
        if (ghosts.zeroValue() != null && inSections(0L, chunkX, chunkZ, sections)) {
            ghostScratch[n++] = 0L;
        }
        for (int i = 0, cap = ghosts.capacity(); i < cap; i++) {
            long key = ghosts.keyAt(i);
            if (ghosts.valueAt(i) != null && inSections(key, chunkX, chunkZ, sections)) {
                if (n == ghostScratch.length) {
                    ghostScratch = Arrays.copyOf(ghostScratch, n * 2);
                }
                ghostScratch[n++] = key;
            }
        }
        for (int i = 0; i < n; i++) {
            ghosts.remove(ghostScratch[i]);
        }
    }

    private static boolean inSections(long key, int chunkX, int chunkZ, int sections) {
        int x = BlockKeys.x(key);
        int y = BlockKeys.y(key);
        int z = BlockKeys.z(key);
        return x >> 4 == chunkX && z >> 4 == chunkZ && (sections & (1 << (y >> 4))) != 0;
    }

    /** Main thread: the client was sent a state for this block that the world did not hold. */
    boolean ghost(int x, int y, int z) {
        return ghostsLost || (!ghosts.isEmpty() && ghosts.containsKey(BlockKeys.block(x, y, z)))
                || lostCount > 0 && lostGhosts.get(BlockKeys.block(x >> 4, y >> 4, z >> 4), 0) != 0;
    }

    /** True if no block is a {@link #ghost}. */
    boolean none() {
        return !ghostsLost && ghosts.isEmpty() && lostCount <= 0;
    }

    int count() {
        return ghosts.size();
    }
}
