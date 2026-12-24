package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/** The {@link BlockRecord}s of the blocks one client touched or was sent, by {@link BlockSync}'s lock. */
final class BlockRecords {
    private final LongObjectMap<BlockRecord> blocks = new LongObjectMap<>();
    /** Pruned records kept for reuse, so a busy area does not allocate one per change. */
    static final int SPARE_RECORDS = 1024;
    private final BlockRecord[] spare = new BlockRecord[SPARE_RECORDS];
    private int spareCount;
    /** Keys a scan found to remove (removal while scanning would move entries past the scan). */
    private long[] scratchKeys = new long[64];
    private int changesSincePrune;
    private boolean overflowed;
    private long overflowSequence;
    private long overflowNanos;

    /** Table slots {@link #settledIn} looks through; a larger table is asked block by block. */
    private static final int MAX_SCAN = 256;

    int size() {
        return blocks.size();
    }

    BlockRecord get(int x, int y, int z) {
        return blocks.get(BlockKeys.block(x, y, z));
    }

    BlockRecord get(long key) {
        return blocks.get(key);
    }

    /** The table was full and dropped every record: the client has to catch up first. */
    boolean lost(long ackedSequence, long now) {
        return overflowed && (overflowSequence >= ackedSequence || now - overflowNanos < BlockSync.WINDOW_NANOS);
    }

    /** True if the block has no record, or one that has settled: the next touch starts a new one. */
    boolean settled(int x, int y, int z, long ackedNow, long now) {
        BlockRecord b = get(x, y, z);
        return b == null || b.settled(ackedNow, now);
    }

    /** True if every block from {@code x0, y0, z0} to {@code x1, y1, z1} is certainly {@link #settled}. */
    boolean settledIn(int x0, int y0, int z0, int x1, int y1, int z1, long ackedNow, long now) {
        if (blocks.size() == 0) {
            return true;
        }
        if (blocks.capacity() > MAX_SCAN || blocks.zeroValue() != null) {
            return false;
        }
        for (int i = 0, cap = blocks.capacity(); i < cap; i++) {
            BlockRecord b = blocks.valueAt(i);
            if (b != null && !b.settled(ackedNow, now)) {
                long key = blocks.keyAt(i);
                int x = BlockKeys.x(key);
                int y = BlockKeys.y(key);
                int z = BlockKeys.z(key);
                if (x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The block's record, started anew if the last one had settled; never null (an overflow leaves a loose one). */
    BlockRecord mark(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        long key = BlockKeys.block(x, y, z);
        BlockRecord b = blocks.get(key);
        if (b == null) {
            b = spareCount > 0 ? spare[--spareCount] : new BlockRecord();
            b.clear(sequence, nanos);
            blocks.put(key, b);
        } else if (b.settled(ackedNow, nanos)) {
            b.start(sequence, nanos);
        } else {
            b.again(sequence, nanos);
        }
        b.sentLast = false;
        if (blocks.size() >= BlockSync.PRUNE_AT && ++changesSincePrune >= BlockSync.PRUNE_AT / 4) {
            changesSincePrune = 0;
            prune(ackedNow, nanos);
            if (blocks.size() > BlockSync.MAX_BLOCKS) {
                dropAll();
                overflowed = true;
                overflowSequence = sequence;
                overflowNanos = nanos;
            }
        }
        return b;
    }

    /** A new world. */
    void clear() {
        dropAll();
        overflowed = false;
        changesSincePrune = 0;
    }

    private void prune(long ackedNow, long now) {
        int n = 0;
        BlockRecord zero = blocks.zeroValue();
        if (zero != null && zero.prunable(ackedNow, now)) {
            scratchKeys[n++] = 0L;
        }
        for (int i = 0, cap = blocks.capacity(); i < cap; i++) {
            BlockRecord b = blocks.valueAt(i);
            if (b != null && b.prunable(ackedNow, now)) {
                if (n == scratchKeys.length) {
                    scratchKeys = Arrays.copyOf(scratchKeys, n * 2);
                }
                scratchKeys[n++] = blocks.keyAt(i);
            }
        }
        for (int i = 0; i < n; i++) {
            release(blocks.remove(scratchKeys[i]));
        }
    }

    /** Every block record dropped (the records kept for reuse as far as they fit). */
    private void dropAll() {
        BlockRecord zero = blocks.zeroValue();
        if (zero != null) {
            release(zero);
        }
        for (int i = 0, cap = blocks.capacity(); i < cap && spareCount < SPARE_RECORDS; i++) {
            BlockRecord b = blocks.valueAt(i);
            if (b != null) {
                release(b);
            }
        }
        blocks.clear(BlockSync.PRUNE_AT * 2);
    }

    private void release(BlockRecord b) {
        if (b != null && spareCount < SPARE_RECORDS) {
            spare[spareCount++] = b;
        }
    }
}
