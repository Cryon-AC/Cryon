package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import java.util.function.LongSupplier;

/**
 * The blocks of a trace for PredictionA. A trace from 2026-11-17 on carries the server's blocks around the player
 * ({@code traceBlock}): a cell is known once it was written or lies well inside the area scanned around a position the
 * player sent (air is not written). Older traces carry none: the floor is inferred from where the client stood (a whole
 * or half block under a position it reported on the ground), every other cell near a position is taken as air and
 * cells at a non-block height under the feet are unknown. The inferred world misses walls, so it measures the model in
 * open play, not the check's verdicts.
 *
 * <p>A trace from 2026-12-21 on also carries the chunk columns the platform follows ({@code traceChunk}, see
 * {@link #chunk}): as in the plugin's prediction world ({@code BukkitPredictionWorld} with {@code BlockSync#column}), a
 * column the client has certainly dropped or never got is empty (air, the player sinks), and one sent or dropped but
 * not yet answered holds unknown cells (the tick is not judged), as does every column not sent since a new world the
 * platform did not follow (the join, before the checks were attached). A trace starts with the columns as they stood
 * ({@code BlockSync.traceColumns}); in one without that start a column it never names was loaded before it started,
 * and one it drops is not known (the plugin follows unloads only after a followed new world).
 */
final class TraceWorld implements PredictionWorld {

    // A primitive map: a lookup allocates nothing, so PerfGuardTest measures PredictionA's allocation, not the world's.
    // One map and one lookup per read (the plugin's prediction world reads a per-tick array; three lookups here were
    // half of the load test's main-thread drain time, 2026-12-21). Per cell: a block's state (never negative), or
    // COVERED_AIR (air inside the scanned area), or FLAGGED (an inferred cell that is not known); a cell not in the map
    // is unknown. Blocks are never removed, and a cell is only flagged when it holds no block, so the order of writes
    // needs nothing more.
    private final LongIntMap cells = new LongIntMap();
    private static final int COVERED_AIR = -2;
    private static final int FLAGGED = -3;
    private boolean recorded;
    /** The trace carries the boxes the platform read ({@link #scan}). */
    private boolean scanned;
    /** {@link #flat}. */
    private boolean flat;
    /** The full block the client last stood on, as the y of its feet, for {@link #flat}. */
    private int floorY = Integer.MIN_VALUE;
    /** The boots' Depth Strider level if known (a test's server-side world), else -1 as in a trace. */
    int depthStrider = -1;
    /** Own placements ({@link #placement}): cell to index in the arrays below. */
    private final LongIntMap placed = new LongIntMap();
    private int[] placedPrior = new int[64];
    private long[] placedNanos = new long[64];
    private long[] placedSettle = new long[64];
    private int placedCount;
    private long tickAcked = Long.MAX_VALUE;
    private long tickNanos = Long.MAX_VALUE;

    // Chunk columns (traceChunk): per column the sequence of its last load or section update, or of its last unload.
    private static final int NONE = Integer.MIN_VALUE;
    private LongIntMap loads = new LongIntMap();
    private LongIntMap unloads = new LongIntMap();
    private boolean chunksReported;
    /** {@link #newWorldWithoutChunks}: the columns come from where the client stood. */
    private boolean columnsInferred;
    /**
     * The sequence of the last new client world: {@link #NO_WORLD} if the trace saw none, MAX_VALUE if the platform did
     * not follow it.
     */
    private long newWorld = NO_WORLD;
    private static final long NO_WORLD = Long.MIN_VALUE;
    private long acked;
    private long columnKey = Long.MIN_VALUE;
    private int columnState;

    /** Forgets everything and gives the memory back: a check that keeps the last view it read must not hold a world. */
    void release() {
        cells.release();
        placed.release();
        loads.release();
        unloads.release();
    }

    /**
     * A {@code traceChunk} record ({@code ConnectionEvents.CHUNK_*}), written after transaction {@code sentSequence}
     * (the replaying context's). Mirrors {@code BlockSync.chunkLoaded/chunkUpdated/chunkUnloaded/clear}.
     */
    void chunk(int kind, int chunkX, int chunkZ, long sentSequence) {
        chunksReported = true;
        columnKey = Long.MIN_VALUE;
        long key = (long) chunkX << 32 | (chunkZ & 0xFFFFFFFFL);
        // Written at the trace's start and already handled: known from its first tick.
        boolean answered = (kind & ConnectionEvents.CHUNK_ANSWERED) != 0;
        kind &= ~ConnectionEvents.CHUNK_ANSWERED;
        int sequence = answered ? -1 : (int) sentSequence;
        if (kind == ConnectionEvents.CHUNK_LOAD) {
            unloads.remove(key);
            loads.put(key, sequence);
        } else if (kind == ConnectionEvents.CHUNK_UPDATE) {
            // The client may still be handling the new sections: the column is not known until it answers.
            if (loads.containsKey(key) || newWorld == NO_WORLD && !unloads.containsKey(key)) {
                loads.put(key, sequence);
            }
        } else if (kind == ConnectionEvents.CHUNK_UNLOAD) {
            loads.remove(key);
            if (newWorld != Long.MAX_VALUE) {
                unloads.put(key, sequence);
            }
        } else if (kind == ConnectionEvents.CHUNK_NEW_WORLD || kind == ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED) {
            loads = new LongIntMap();
            unloads = new LongIntMap();
            newWorld = kind == ConnectionEvents.CHUNK_NEW_WORLD ? sequence : Long.MAX_VALUE;
        }
    }

    /**
     * The client entered a new world in a trace from before the chunk records (2026-12-21): which columns it has got is
     * not known until it stands in or beside them. Until its column comes it sinks (-0.098 a tick) in the loaded one the
     * replay would see.
     */
    void newWorldWithoutChunks() {
        if (!chunksReported || columnsInferred) {
            chunk(ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED, 0, 0, 0L);
            columnsInferred = true;
        }
    }

    private void inferColumns(int bx, int bz) {
        for (int i = -1; i <= 1; i++) {
            for (int k = -1; k <= 1; k++) {
                chunk(ConnectionEvents.CHUNK_LOAD | ConnectionEvents.CHUNK_ANSWERED, (bx >> 4) + i, (bz >> 4) + k, 0L);
            }
        }
    }

    /** {@code BlockSync.column} for the tick set by {@link #at}; every column is loaded in a trace without chunks. */
    private int column(int x, int z) {
        long key = (long) (x >> 4) << 32 | ((z >> 4) & 0xFFFFFFFFL);
        if (key == columnKey) {
            return columnState;
        }
        int load = loads.get(key, NONE);
        int state;
        if (load != NONE) {
            state = load < acked ? BlockSync.COLUMN_LOADED : BlockSync.COLUMN_UNKNOWN;
        } else if (newWorld == NO_WORLD) {
            // A trace without the columns at its start: loaded if it never names one, not known once it drops it.
            state = unloads.containsKey(key) ? BlockSync.COLUMN_UNKNOWN : BlockSync.COLUMN_LOADED;
        } else if (newWorld == Long.MAX_VALUE || newWorld >= acked) {
            state = BlockSync.COLUMN_UNKNOWN;
        } else {
            int unload = unloads.get(key, NONE);
            state = unload == NONE || unload < acked ? BlockSync.COLUMN_EMPTY : BlockSync.COLUMN_UNKNOWN;
        }
        columnKey = key;
        columnState = state;
        return state;
    }

    @Override
    public boolean columnLoaded(int x, int z) {
        return !chunksReported || column(x, z) != BlockSync.COLUMN_EMPTY;
    }

    /** The platform followed the client's chunks from too late on to know whether it has this one. */
    boolean columnUntold(int x, int z) {
        return newWorld == Long.MAX_VALUE && !loads.containsKey((long) (x >> 4) << 32 | ((z >> 4) & 0xFFFFFFFFL));
    }

    /** The client certainly has the column at the tick set by {@link #at}. */
    boolean columnCertain(int x, int z) {
        return !chunksReported || column(x, z) == BlockSync.COLUMN_LOADED;
    }

    /**
     * {@code traceScan} (from 2026-12-22): the platform read every cell of the box, so one with no block written is
     * air, not inferred.
     */
    /** {@code traceScan} with reset: every cell known so far is void (the blocks written next are the whole world). */
    void forgetBlocks() {
        cells.clear();
    }

    void scan(int x0, int y0, int z0, int x1, int y1, int z1) {
        recorded = true;
        scanned = true;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    long k = key(x, y, z);
                    if (cells.get(k, UNKNOWN) < 0) {
                        cells.put(k, COVERED_AIR);
                    }
                }
            }
        }
    }

    /** A trace's block, column and box records into this world; {@code sent}: the last transaction sent. */
    class Records extends NoOpConnectionEvents {
        private final LongSupplier sent;

        Records(LongSupplier sent) {
            this.sent = sent;
        }

        @Override
        public void traceBlock(long nanos, int x, int y, int z, int state) {
            block(x, y, z, state);
        }

        @Override
        public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
            chunk(kind, chunkX, chunkZ, sent.getAsLong());
        }

        @Override
        public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
            if (reset) {
                forgetBlocks();
            }
            scan(x0, y0, z0, x1, y1, z1);
        }
    }

    void block(int x, int y, int z, int state) {
        if (state < 0) {
            throw new IllegalArgumentException("block state " + state);
        }
        recorded = true;
        cells.put(key(x, y, z), state);
    }

    /**
     * A simulation's own placement over air, as the plugin's {@code BlockSync} knows it: the server set {@code state}
     * at {@code nanos} (the click's arrival) and the first transaction written after its echo is {@code settleSequence}.
     * A tick whose flying packet arrived before the click sees air, a later one the block {@link #OR_AIR} until the
     * client answered that transaction, then the block. Another change of the cell is a plain {@link #block}. A cell
     * dug out within {@code BlockSync.WINDOW_NANOS} held a block before that: not known until then, as in the plugin.
     */
    void placement(int x, int y, int z, int state, long nanos, long settleSequence) {
        long k = key(x, y, z);
        int prior = cells.get(k, Integer.MIN_VALUE);
        if (prior < 0) {
            prior = Integer.MIN_VALUE; // covered air, flagged or unknown: no block known there
        }
        if (prior == state) {
            return;
        }
        block(x, y, z, state);
        if (prior != 0 || state == 0) {
            placed.remove(k);
            return;
        }
        int last = placed.get(k, -1);
        boolean dug = last >= 0 && nanos - placedNanos[last] < BlockSync.WINDOW_NANOS;
        int i = timed(k);
        placedPrior[i] = dug ? UNKNOWN : prior;
        placedNanos[i] = nanos;
        placedSettle[i] = settleSequence;
    }

    /**
     * The client's own dig of a known block, as {@code BlockSync.clientState} follows it: a tick whose flying packet
     * arrived before the dig finished ({@code nanos}, the arrival of its {@code C07}) still stands on the block, a later
     * one finds air (the client removed it in that tick), or the block again while the server may have refused it,
     * until the first transaction written after the change ({@code settleSequence}) is answered.
     */
    void dig(int x, int y, int z, long nanos, long settleSequence) {
        long k = key(x, y, z);
        int prior = cells.get(k, Integer.MIN_VALUE);
        if (prior <= 0) {
            block(x, y, z, 0); // nothing known there, or air already: a plain change
            placed.remove(k);
            return;
        }
        int i = timed(k);
        block(x, y, z, 0);
        placedPrior[i] = prior;
        placedNanos[i] = nanos;
        placedSettle[i] = settleSequence;
    }

    /** The slot of a timed change at {@code k}, new or the cell's last. */
    private int timed(long k) {
        int i = placed.get(k, -1);
        if (i < 0) {
            if (placedCount == placedPrior.length) {
                placedPrior = java.util.Arrays.copyOf(placedPrior, placedCount * 2);
                placedNanos = java.util.Arrays.copyOf(placedNanos, placedCount * 2);
                placedSettle = java.util.Arrays.copyOf(placedSettle, placedCount * 2);
            }
            i = placedCount++;
            placed.put(k, i);
        }
        return i;
    }

    boolean recorded() {
        return recorded;
    }

    /** What the trace has told of the block, whatever the client had of it: -1 if nothing. */
    int told(int x, int y, int z) {
        int s = cells.get(key(x, y, z), UNKNOWN);
        return s >= 0 ? s : s == COVERED_AIR ? 0 : UNKNOWN;
    }

    /** The trace names the chunk columns the client has ({@link #chunk}). */
    boolean chunksRecorded() {
        return chunksReported && !columnsInferred;
    }

    /** A position the client sent: the server scanned around it (traces with blocks), or the floor under it. */
    void position(double x, double y, double z, boolean onGround) {
        if (onGround && y == floor(y)) {
            floorY = (int) y;
        }
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        if (columnsInferred && onGround) {
            inferColumns(bx, bz);
        }
        if (scanned) {
            // The trace names the boxes itself. A burst of positions may run ahead of them: those cells are not known yet.
            return;
        }
        if (recorded) {
            for (int i = -3; i <= 3; i++) {
                for (int j = -2; j <= 3; j++) {
                    for (int k = -3; k <= 3; k++) {
                        cover(key(bx + i, by + j, bz + k));
                    }
                }
            }
            return;
        }
        for (int i = -2; i <= 2; i++) {
            for (int j = -1; j <= 3; j++) {
                for (int k = -2; k <= 2; k++) {
                    cover(key(bx + i, by + j, bz + k));
                }
            }
        }
        if (!onGround) {
            return;
        }
        double frac = y - by;
        // Only a floor all four corners stand over is certain; a corner over another cell may hang over air.
        int c0x = floor(x - 0.3D);
        int c1x = floor(x + 0.3D);
        int c0z = floor(z - 0.3D);
        int c1z = floor(z + 0.3D);
        boolean one = c0x == c1x && c0z == c1z;
        for (int cx = c0x; cx <= c1x; cx++) {
            for (int cz = c0z; cz <= c1z; cz++) {
                long under = key(cx, by - 1, cz);
                long at = key(cx, by, cz);
                if (one && frac == 0.0D) {
                    cells.put(under, 1 << 4);
                } else if (one && frac == 0.5D) {
                    cells.put(at, 44 << 4);
                } else {
                    if (cells.get(at, FLAGGED) < 0) {
                        cells.put(at, FLAGGED);
                    }
                    if (cells.get(under, FLAGGED) < 0) {
                        cells.put(under, FLAGGED);
                    }
                }
            }
        }
    }

    @Override
    public int state(int x, int y, int z) {
        if (chunksReported) {
            int column = column(x, z);
            if (column == BlockSync.COLUMN_EMPTY) {
                return 0;
            }
            if (column == BlockSync.COLUMN_UNKNOWN && y >= 0 && y <= 255) {
                return UNKNOWN;
            }
        }
        long k = key(x, y, z);
        int s = cells.get(k, UNKNOWN);
        if (s >= 0 && placedCount > 0) {
            int i = placed.get(k, -1);
            if (i >= 0 && tickNanos < placedNanos[i]) {
                return placedPrior[i];
            }
            if (i >= 0 && tickAcked < placedSettle[i]) {
                if (placedPrior[i] == UNKNOWN) {
                    return UNKNOWN;
                }
                return BlockStates.either(s, placedPrior[i]); // a placement: the block or air; a dig: air or the block
            }
        }
        if (flat && !recorded && s < 0 && floorY != Integer.MIN_VALUE) {
            return y < floorY ? 1 << 4 : 0;
        }
        return s >= 0 ? s : s == COVERED_AIR ? 0 : UNKNOWN;
    }

    /**
     * For a trace without blocks: what the client did not stand on is air, and stone below the floor it last stood on.
     * Right on the flat arenas most duels were recorded on, so that most of their ticks can be judged; wrong at walls
     * and steps, so a miss here proves nothing on its own.
     */
    void flat() {
        flat = true;
    }

    /** A cell inside the scanned area: air unless a block or a flag is already there. */
    private void cover(long k) {
        if (cells.get(k, UNKNOWN) == UNKNOWN) {
            cells.put(k, COVERED_AIR);
        }
    }

    @Override
    public void at(long ackedSequence) {
        acked(ackedSequence);
        tickAcked = Long.MAX_VALUE;
        tickNanos = Long.MAX_VALUE;
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        acked(ackedSequence);
        tickAcked = ackedSequence;
        this.tickNanos = tickNanos;
    }

    private void acked(long ackedSequence) {
        if (ackedSequence != acked) {
            acked = ackedSequence;
            columnKey = Long.MIN_VALUE;
        }
    }

    @Override
    public int depthStrider() {
        return depthStrider;
    }


    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    /** Open-addressing long to int map (linear probing; removal by backward shift). Test code. */
    static final class LongIntMap {
        private static final long EMPTY = Long.MIN_VALUE;
        private long[] keys = newKeys(1024);
        private int[] values = new int[1024];
        private int size;

        private static long[] newKeys(int n) {
            long[] k = new long[n];
            java.util.Arrays.fill(k, EMPTY);
            return k;
        }

        private int slot(long key) {
            long h = key * 0x9E3779B97F4A7C15L;
            return (int) (h ^ (h >>> 32)) & (keys.length - 1);
        }

        int get(long key, int missing) {
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    return values[i];
                }
                i = (i + 1) & (keys.length - 1);
            }
            return missing;
        }

        void clear() {
            java.util.Arrays.fill(keys, EMPTY);
            size = 0;
        }

        /** Empties the map and gives its arrays back ({@link TraceWorld#release}). */
        void release() {
            keys = newKeys(1024);
            values = new int[1024];
            clear();
        }

        boolean containsKey(long key) {
            return get(key, Integer.MIN_VALUE) != Integer.MIN_VALUE;
        }

        void put(long key, int value) {
            if ((size + 1) * 2 > keys.length) {
                grow();
            }
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    values[i] = value;
                    return;
                }
                i = (i + 1) & (keys.length - 1);
            }
            keys[i] = key;
            values[i] = value;
            size++;
        }

        void remove(long key) {
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    keys[i] = EMPTY;
                    size--;
                    // Re-insert the rest of the cluster so lookups keep working.
                    int j = (i + 1) & (keys.length - 1);
                    while (keys[j] != EMPTY) {
                        long k = keys[j];
                        int v = values[j];
                        keys[j] = EMPTY;
                        size--;
                        put(k, v);
                        j = (j + 1) & (keys.length - 1);
                    }
                    return;
                }
                i = (i + 1) & (keys.length - 1);
            }
        }

        private void grow() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            keys = newKeys(oldKeys.length * 2);
            values = new int[oldKeys.length * 2];
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != EMPTY) {
                    put(oldKeys[i], oldValues[i]);
                }
            }
        }
    }
}
