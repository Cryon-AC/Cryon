package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockStates;

import java.util.Arrays;

/**
 * The section packets a client may still have to handle, each with the tick it was sent in. A block of theirs without a
 * {@link CellHistory} changed with them alone, so what the client holds is the shared copy as of one of those ticks.
 */
final class SentSections {

    /** More than every chunk in view, twice. */
    private static final int MAX = 2048;
    private static final int KEEP = 256;
    private static final int STRIDE = 5;

    /** Chunk, mask, sequence, tick, the packet's time. */
    private long[] sent = new long[STRIDE * 8];
    private int from;
    private int size;

    /** False if there were too many to keep. */
    boolean add(long chunk, int mask, long sequence, int tick, long packet) {
        if (size - from == MAX) {
            return false;
        }
        if (size * STRIDE == sent.length) {
            if (from > size / 2) {
                System.arraycopy(sent, from * STRIDE, sent, 0, (size - from) * STRIDE);
                size -= from;
                from = 0;
            } else {
                sent = Arrays.copyOf(sent, 2 * sent.length);
            }
        }
        int at = size * STRIDE;
        sent[at] = chunk;
        sent[at + 1] = mask;
        sent[at + 2] = sequence;
        sent[at + 3] = tick;
        sent[at + 4] = packet;
        size++;
        return true;
    }

    /**
     * What a block without a history may be in a client tick at {@code nanos} that had answered
     * {@code acked}; {@code done}: the last tick.
     */
    void read(WorldBlocks world, int x, int y, int z, long acked, long nanos, int done, StateSet out) {
        out.size = 0;
        int after = -1;
        for (int i = from * STRIDE; i < size * STRIDE; i += STRIDE) {
            if (!within(x, y, z, sent[i], (int) sent[i + 1])) {
                continue;
            }
            if (sent[i + 2] >= acked) {
                // It may not have this one: then it holds what was sent before it.
                out.add(after < 0 ? world.at(x, y, z, (int) sent[i + 3] - 1) : brought(world, x, y, z, after, done));
            }
            if (CellHistory.later(sent[i + 2], sent[i + 4], acked, nanos)) {
                return;
            }
            after = i;
        }
        out.add(after < 0 ? world.at(x, y, z, done) : brought(world, x, y, z, after, done));
    }

    /**
     * What the packet at {@code i} brought. While too much of the section was unsent, the copy did not take over what
     * did go out: that is in the first tick after it, and any other change since has a history.
     */
    private int brought(WorldBlocks world, int x, int y, int z, int i, int done) {
        int tick = (int) sent[i + 3];
        long section = BlockKeys.key(x >> 4, y >> 4, z >> 4);
        TickChanges changes = world.changes(tick);
        while (changes != null && changes.isPendingSection(section)) {
            changes = ++tick > done ? null : world.changes(tick);
        }
        // Changed again in the same tick, before the packet was made or after it.
        return changes == null || changes.isPending(BlockKeys.key(x, y, z)) ? BlockStates.UNKNOWN : world.at(x, y, z, tick);
    }

    /** {@link BlockStates#decidedBy} for such a block: the one packet it may hold or not, else the block itself. */
    long decidedBy(int x, int y, int z, long acked, long nanos) {
        long by = 0L;
        for (int i = from * STRIDE; i < size * STRIDE; i += STRIDE) {
            if (sent[i + 2] == acked && !CellHistory.later(acked, sent[i + 4], acked, nanos)
                    && within(x, y, z, sent[i], (int) sent[i + 1])) {
                by = by == 0L ? sent[i + 4] : Long.MIN_VALUE | BlockKeys.key(x, y, z);
            }
        }
        return by;
    }

    /** Begins a history of the block with the packets it may still have to handle. */
    void begin(CellHistory h, WorldBlocks world, int done) {
        int x = BlockKeys.x(h.cell);
        int y = BlockKeys.y(h.cell);
        int z = BlockKeys.z(h.cell);
        boolean first = true;
        for (int i = from * STRIDE; i < size * STRIDE; i += STRIDE) {
            if (within(x, y, z, sent[i], (int) sent[i + 1])) {
                if (first) {
                    h.begin(h.cell, world.at(x, y, z, (int) sent[i + 3] - 1));
                    first = false;
                }
                h.sent(brought(world, x, y, z, i, done), sent[i + 2], sent[i + 4]);
            }
        }
        if (first) {
            h.begin(h.cell, world.at(x, y, z, done));
        }
    }

    /** No client tick that had answered less than {@code acked} will be read, nor its own actions come, any more. */
    void settle(long acked) {
        while (from < size && sent[from * STRIDE + 2] < acked) {
            from++;
        }
        if (from == size) {
            clear();
        }
    }

    boolean any() {
        return size > from;
    }

    void clear() {
        from = 0;
        size = 0;
        if (sent.length > STRIDE * KEEP) {
            sent = new long[STRIDE * 8];
        }
    }

    static boolean within(int x, int y, int z, long chunk, int mask) {
        return x >> 4 == BlockKeys.x(chunk) && z >> 4 == BlockKeys.z(chunk) && (mask >> (y >> 4) & 1) != 0;
    }
}
