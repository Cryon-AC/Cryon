package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/**
 * Which chunk columns a client has. One it has none of is all air to it, whatever the world holds there, and 1.8.9 lets
 * the player sink in it at 0.1 a tick.
 */
final class SentColumns {

    /** The last load or unload written for a column. */
    private static final class Column {
        /** What the client has before it, if {@link #sure}, and after it. */
        boolean before;
        boolean sure;
        boolean now;
        long sequence;
        long packet;
        int tick;
    }

    private final LongObjectMap<Column> columns = new LongObjectMap<>();
    /** Unloads the client may not have handled, oldest first. */
    private long[] unloads = new long[16];
    private int unloadCount;
    /** What it has of a column nothing was written for. */
    private boolean others = true;
    private long settled = Long.MIN_VALUE;
    /** Places in the chunk that stands for every column the client lacks where something was set, {@link #ANY} for all. */
    private final int[] blank = new int[16];
    private int blankCount;
    private static final int ANY = -1;

    /** {@code others}: whether the client may have columns from before the first one noted. */
    void clear(boolean others) {
        this.others = others;
        columns.clear();
        unloadCount = 0;
        blankCount = 0;
    }

    /**
     * Something was set at the block while the client may have lacked its column. It then has it in every column it lacks
     * ({@code ChunkProviderClient.blankChunk}): that place is not known in them from now on.
     */
    void setInBlank(int x, int y, int z) {
        if (blankCount != ANY && isBlank(x, y, z)) {
            if (blankCount == blank.length) {
                blankCount = ANY;
            } else {
                blank[blankCount++] = y << 8 | (z & 15) << 4 | x & 15;
            }
        }
    }

    boolean isBlank(int x, int y, int z) {
        for (int i = 0; i < blankCount; i++) {
            if (blank[i] == (y << 8 | (z & 15) << 4 | x & 15)) {
                return false;
            }
        }
        return blankCount != ANY;
    }

    /** Whether the client is sent the column's changes: it has it, or has it once it handles what was sent. */
    boolean follows(int x, int z) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        return c == null ? others : c.now;
    }

    void sent(long chunk, boolean load, long sequence, long packet, int tick) {
        Column c = columns.get(chunk);
        if (c == null) {
            c = new Column();
            c.now = others;
            c.sequence = Long.MIN_VALUE;
            columns.put(chunk, c);
        }
        // The server sends no column the client has, as a rule: the first of one that may have been there shows it was not.
        c.sure = c.sequence == Long.MIN_VALUE ? !(load && c.now) : c.sequence < settled || c.sure && c.before == c.now;
        c.before = c.now;
        c.now = load;
        c.sequence = sequence;
        c.packet = packet;
        c.tick = tick;
        if (!load) {
            if (unloadCount == unloads.length) {
                unloads = Arrays.copyOf(unloads, 2 * unloadCount);
            }
            unloads[unloadCount++] = chunk;
        }
    }

    /** As {@link PlayerBlocks#column}. */
    int at(int x, int z, long acked, long nanos) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        if (c == null) {
            return others ? PlayerBlocks.LOADED : PlayerBlocks.EMPTY;
        }
        boolean later = CellHistory.later(c.sequence, c.packet, acked, nanos);
        if (!later && c.sequence < acked || c.sure && c.before == c.now) {
            return c.now ? PlayerBlocks.LOADED : PlayerBlocks.EMPTY;
        }
        if (!later || !c.sure) {
            return PlayerBlocks.MAYBE;
        }
        return c.before ? PlayerBlocks.LOADED : PlayerBlocks.EMPTY;
    }

    /** Whether {@link #at} may be another in a later client tick that had answered the same. */
    boolean timed(int x, int z, long acked) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        return c != null && c.sequence >= acked;
    }

    /** The tick the column was sent to the client in, if that is what it has or gets; -1 if that is not known. */
    int sentIn(int x, int z) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        return c == null || !c.now || c.before ? -1 : c.tick;
    }

    /**
     * The last tick, up to {@code done}, whose changes of the column were sent to the client: none are after an unload,
     * and one in the unload's own tick that was sent has its own packet.
     */
    int followed(int x, int z, int done) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        return c == null || c.now ? done : Math.min(done, c.tick - 1);
    }

    /** Whether the last packet of the column was a load. */
    boolean loads(int x, int z) {
        return columns.get(BlockKeys.key(x >> 4, 0, z >> 4)).now;
    }

    /** The packet that decides whether the client has the column in that tick, or 0 if it is certain or not one alone. */
    long decidedBy(int x, int z, long acked, long nanos) {
        Column c = columns.get(BlockKeys.key(x >> 4, 0, z >> 4));
        return c != null && c.sure && c.before != c.now && c.sequence == acked
                && !CellHistory.later(acked, c.packet, acked, nanos) ? c.packet : 0L;
    }

    /** No client tick that had answered less than {@code acked} will be read any more. */
    void settle(long acked) {
        settled = acked;
        int left = 0;
        for (int i = 0; i < unloadCount; i++) {
            Column c = columns.get(unloads[i]);
            if (c == null || c.now) {
                continue;
            }
            if (c.sequence >= acked) {
                unloads[left++] = unloads[i];
            } else if (!others) {
                columns.remove(unloads[i]);
            }
        }
        unloadCount = left;
    }
}
