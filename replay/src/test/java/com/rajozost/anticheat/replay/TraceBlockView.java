package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.check.wall.RayShapes;

/**
 * WallA's blocks from a trace with blocks (2026-11-17 on), as the plugin's {@code BukkitBlockView} counts them: a full
 * cube for the 1.8.9 ray trace in every state, recorded, and not written for {@link BlockSync#WINDOW_NANOS}. A trace
 * writes a cell when it first enters the scanned area or changes, so a wall counts only once the player has been near
 * it that long (stricter than the plugin, never looser). Cells the trace did not record are not walls.
 */
final class TraceBlockView implements BlockView {

    /** Legacy ids of {@code BukkitBlockView.FULL_CUBES}. */
    private static final int[] FULL_CUBE_IDS = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24,
            25, 35, 41, 42, 43, 45, 46, 47, 48, 49, 52, 56, 57, 58, 61, 62, 73, 74, 79, 80, 82, 84, 86, 87, 89, 91, 95,
            97, 98, 99, 100, 103, 110, 112, 121, 123, 124, 125, 129, 133, 152, 153, 155, 158, 159, 161, 162, 168, 169,
            170, 172, 173, 174, 179, 181};
    private static final boolean[] FULL = new boolean[4096];

    static {
        for (int id : FULL_CUBE_IDS) {
            FULL[id] = true;
        }
    }

    private final TraceWorld blocks;
    /** The client's own blocks as the plugin follows them, or null: the trace's. */
    private final ReplayBlocks own;
    private final TraceWorld.LongIntMap written = new TraceWorld.LongIntMap();
    /** Cells inside a box the platform read ({@code traceScan}): ms since the origin at which they were first read. */
    private final TraceWorld.LongIntMap scanned = new TraceWorld.LongIntMap();
    private boolean scans;
    private long origin = Long.MIN_VALUE;
    private long now;
    private long readNanos;

    TraceBlockView(TraceWorld blocks) {
        this(blocks, null);
    }

    TraceBlockView(TraceWorld blocks, ReplayBlocks own) {
        this.blocks = blocks;
        this.own = own;
    }

    @Override
    public void readAt(long nanos) {
        readNanos = nanos;
    }

    private int state(int x, int y, int z, long ackedSequence) {
        return own != null ? own.exact(x, y, z, ackedSequence, readNanos) : blocks.state(x, y, z);
    }

    /** As {@link TraceWorld#release}, with the world behind it. */
    void release() {
        written.release();
        scanned.release();
        blocks.release();
        if (own != null) {
            own.release();
        }
    }

    void written(long nanos, int x, int y, int z) {
        if (origin == Long.MIN_VALUE) {
            origin = nanos;
        }
        written.put(key(x, y, z), (int) ((nanos - origin) / 1_000_000L));
    }

    void at(long nanos) {
        now = nanos;
        readNanos = nanos;
    }

    /** {@code traceScan}: every cell of the box was read from now on; one with no block written is air. */
    void scan(long nanos, int x0, int y0, int z0, int x1, int y1, int z1) {
        if (origin == Long.MIN_VALUE) {
            origin = nanos;
        }
        scans = true;
        int ms = (int) ((nanos - origin) / 1_000_000L);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    long k = key(x, y, z);
                    if (scanned.get(k, Integer.MIN_VALUE) == Integer.MIN_VALUE) {
                        scanned.put(k, ms);
                    }
                }
            }
        }
    }

    /** A {@code traceBlock} record into both. */
    static void block(TraceWorld world, TraceBlockView view, long nanos, int x, int y, int z, int state) {
        world.block(x, y, z, state);
        view.written(nanos, x, y, z);
    }

    /** A {@code traceScan} record into both: on a reset everything known before is void first. */
    static void scan(TraceWorld world, TraceBlockView view, long nanos, boolean reset, int x0, int y0, int z0, int x1,
                     int y1, int z1) {
        if (reset) {
            world.forgetBlocks();
            view.forget();
        }
        world.scan(x0, y0, z0, x1, y1, z1);
        view.scan(nanos, x0, y0, z0, x1, y1, z1);
    }

    /** {@code traceScan} with reset: what was written and read before is void. */
    void forget() {
        written.clear();
        scanned.clear();
    }

    /** True if the trace names its scan boxes (from 2026-12-22): air is then known, not inferred. */
    boolean scans() {
        return scans;
    }

    /**
     * The state the client certainly had at {@code x, y, z} now, as the plugin's {@code BlockSync} decides it, or -1:
     * a recorded block not written for {@link BlockSync#WINDOW_NANOS}, or air in a cell read that long ago and not
     * written since (a block that became air is written as air).
     */
    int certainState(int x, int y, int z) {
        int state = blocks.state(x, y, z);
        if (state < 0 || (state & BlockSync.OR_AIR) != 0) {
            return -1;
        }
        long k = key(x, y, z);
        long age = (now - origin) / 1_000_000L;
        long window = BlockSync.WINDOW_NANOS / 1_000_000L;
        int w = written.get(k, Integer.MIN_VALUE);
        if (w != Integer.MIN_VALUE) {
            return age - w >= window ? state : -1;
        }
        int read = scanned.get(k, Integer.MIN_VALUE);
        return state == 0 && read != Integer.MIN_VALUE && age - read >= window ? 0 : -1;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        int state = state(x, y, z, ackedSequence);
        if (state <= 0 || !FULL[(state >> 4) & 0xFFF]) {
            return false;
        }
        return settled(x, y, z);
    }

    /** The block the client certainly had, as {@code BukkitBlockView} reads it for the lower poses' room. */
    @Override
    public int type(int x, int y, int z, long ackedSequence) {
        int state = y < 0 || y > 255 ? 0 : own != null ? state(x, y, z, ackedSequence) : certainState(x, y, z);
        return state < 0 ? -1 : state >> 4 & 0xFFF;
    }

    @Override
    public boolean shapes() {
        return true;
    }

    /** WallD's shapes as the plugin's {@code BukkitBlockView} reads them, under the same recording rule. */
    @Override
    public int rayShape(int x, int y, int z, long ackedSequence) {
        int state = state(x, y, z, ackedSequence);
        if (state <= 0) {
            return RayShapes.NONE;
        }
        int shape;
        if (RayShapes.door(state >>> 4)) {
            int oy = (state & 8) != 0 ? y - 1 : y + 1;
            int other = state(x, oy, z, ackedSequence);
            shape = other > 0 && settled(x, oy, z) ? RayShapes.door(state, other) : RayShapes.NONE;
        } else if (RayShapes.connects(state >>> 4)) {
            shape = RayShapes.connected(state, neighbour(x, y, z - 1, ackedSequence),
                    neighbour(x, y, z + 1, ackedSequence), neighbour(x - 1, y, z, ackedSequence),
                    neighbour(x + 1, y, z, ackedSequence));
        } else {
            shape = RayShapes.shape(state);
        }
        return shape != RayShapes.NONE && settled(x, y, z) ? shape : RayShapes.NONE;
    }

    /** A recorded, settled neighbour's state; -1 otherwise (a cell the trace did not record may hold anything). */
    private int neighbour(int x, int y, int z, long ackedSequence) {
        int state = state(x, y, z, ackedSequence);
        return state >= 0 && settled(x, y, z) ? state : -1;
    }

    /** True if the cell was recorded and not written for {@link BlockSync#WINDOW_NANOS}. */
    boolean settled(int x, int y, int z) {
        if (own != null) {
            // Its own blocks are the ones it is certain to have.
            return true;
        }
        int ms = written.get(key(x, y, z), Integer.MIN_VALUE);
        return ms != Integer.MIN_VALUE && (now - origin) / 1_000_000L - ms >= BlockSync.WINDOW_NANOS / 1_000_000L;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }
}
