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
    private final TraceWorld.LongIntMap written = new TraceWorld.LongIntMap();
    private long origin = Long.MIN_VALUE;
    private long now;

    TraceBlockView(TraceWorld blocks) {
        this.blocks = blocks;
    }

    void written(long nanos, int x, int y, int z) {
        if (origin == Long.MIN_VALUE) {
            origin = nanos;
        }
        written.put(key(x, y, z), (int) ((nanos - origin) / 1_000_000L));
    }

    void at(long nanos) {
        now = nanos;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        int state = blocks.state(x, y, z);
        if (state <= 0 || !FULL[(state >> 4) & 0xFFF]) {
            return false;
        }
        return settled(x, y, z);
    }

    @Override
    public boolean shapes() {
        return true;
    }

    /** WallD's shapes as the plugin's {@code BukkitBlockView} reads them, under the same recording rule. */
    @Override
    public int rayShape(int x, int y, int z, long ackedSequence) {
        int state = blocks.state(x, y, z);
        if (state <= 0) {
            return RayShapes.NONE;
        }
        int shape;
        if (RayShapes.door(state >>> 4)) {
            int oy = (state & 8) != 0 ? y - 1 : y + 1;
            int other = blocks.state(x, oy, z);
            shape = other > 0 && settled(x, oy, z) ? RayShapes.door(state, other) : RayShapes.NONE;
        } else if (RayShapes.connects(state >>> 4)) {
            shape = RayShapes.connected(state, neighbour(x, y, z - 1), neighbour(x, y, z + 1), neighbour(x - 1, y, z),
                    neighbour(x + 1, y, z));
        } else {
            shape = RayShapes.shape(state);
        }
        return shape != RayShapes.NONE && settled(x, y, z) ? shape : RayShapes.NONE;
    }

    /** A recorded, settled neighbour's state; -1 otherwise (a cell the trace did not record may hold anything). */
    private int neighbour(int x, int y, int z) {
        int state = blocks.state(x, y, z);
        return state >= 0 && settled(x, y, z) ? state : -1;
    }

    /** True if the cell was recorded and not written for {@link BlockSync#WINDOW_NANOS}. */
    boolean settled(int x, int y, int z) {
        int ms = written.get(key(x, y, z), Integer.MIN_VALUE);
        return ms != Integer.MIN_VALUE && (now - origin) / 1_000_000L - ms >= BlockSync.WINDOW_NANOS / 1_000_000L;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }
}
