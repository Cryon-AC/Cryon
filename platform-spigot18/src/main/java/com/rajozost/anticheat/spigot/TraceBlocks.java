package com.rajozost.anticheat.spigot;

import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The blocks around one traced player, main thread only. Each server tick it reads the cells around the player and
 * returns the ones that are new or changed since they were last written, so a trace holds the collision world the
 * movement checks need without whole chunks. Costs nothing unless a trace runs.
 */
final class TraceBlocks {

    /** First scan: a wider area, so the replay knows the ground the trace starts on. */
    private static final int FIRST_RADIUS = 8;
    private static final int FIRST_DOWN = 4;
    private static final int FIRST_UP = 5;
    /** Every tick after: a player rarely moves more than a block or two per tick. */
    private static final int RADIUS = 4;
    private static final int DOWN = 3;
    private static final int UP = 4;
    /** Beyond this many remembered cells the memory starts over (and cells are written again). */
    private static final int MAX_CELLS = 1_000_000;

    private final Map<Long, Integer> written = new HashMap<>();
    private UUID world;
    private int[] out = new int[256];
    private int count;

    /**
     * Cells around {@code x, y, z} whose state ({@code id << 4 | data}) differs from what was last written, as
     * {x, y, z, state} quadruples in {@link #result()}; returns how many.
     */
    @SuppressWarnings("deprecation") // 1.8 sends id << 4 | data; Bukkit 1.8 still names blocks by both
    int scan(World w, double x, double y, double z) {
        count = 0;
        boolean first = !w.getUID().equals(world) || written.size() > MAX_CELLS;
        if (first) {
            written.clear();
            world = w.getUID();
        }
        int r = first ? FIRST_RADIUS : RADIUS;
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        int y0 = Math.max(0, by - (first ? FIRST_DOWN : DOWN));
        int y1 = Math.min(255, by + (first ? FIRST_UP : UP));
        for (int cx = bx - r; cx <= bx + r; cx++) {
            for (int cz = bz - r; cz <= bz + r; cz++) {
                if (!w.isChunkLoaded(cx >> 4, cz >> 4)) {
                    continue;
                }
                for (int cy = y0; cy <= y1; cy++) {
                    Block b = w.getBlockAt(cx, cy, cz);
                    int state = b.getTypeId() << 4 | (b.getData() & 0xF);
                    Integer old = written.put(key(cx, cy, cz), state);
                    if (old == null ? state != 0 : old != state) {
                        // Air is the replay's default: only written when a block there became air.
                        add(cx, cy, cz, state);
                    }
                }
            }
        }
        return count;
    }

    /** Forget what was written: the next scan writes the whole (wider) surroundings again. */
    void reset() {
        written.clear();
        world = null;
    }

    int[] result() {
        return out;
    }

    private void add(int x, int y, int z, int state) {
        if (count * 4 + 4 > out.length) {
            int[] bigger = new int[out.length * 2];
            System.arraycopy(out, 0, bigger, 0, count * 4);
            out = bigger;
        }
        int i = count * 4;
        out[i] = x;
        out[i + 1] = y;
        out[i + 2] = z;
        out[i + 3] = state;
        count++;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
