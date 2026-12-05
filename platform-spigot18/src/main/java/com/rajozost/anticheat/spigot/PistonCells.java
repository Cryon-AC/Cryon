package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.Block;

/**
 * The cells pistons changed in the last {@link BlockSync#WINDOW_NANOS}, each with its state before the move and the
 * piston that moved it. Main thread only. A cell two moves changed in the window is not known ({@link #piston} -1).
 */
final class PistonCells {

    private static final class Entry {
        final UUID world;
        final long key;
        final long nanos;

        Entry(UUID world, long key, long nanos) {
            this.world = world;
            this.key = key;
            this.nanos = nanos;
        }
    }

    // world -> cell key -> {piston key, state before, nanos}; piston key -1: several moves.
    private final Map<UUID, Map<Long, long[]>> cells = new HashMap<>();
    private final ArrayDeque<Entry> order = new ArrayDeque<>();
    private UUID world;
    private long piston;
    private long nanos;

    /** A move of the piston {@code pistonKey} starts; {@link #cell} adds what it changes. */
    void begin(World world, long pistonKey, long nanos) {
        this.world = world.getUID();
        this.piston = pistonKey;
        this.nanos = nanos;
    }

    void cell(Block block, int before) {
        Map<Long, long[]> byKey = cells.get(world);
        if (byKey == null) {
            byKey = new HashMap<>();
            cells.put(world, byKey);
        }
        long key = key(block.getX(), block.getY(), block.getZ());
        long[] c = byKey.get(key);
        if (c != null && nanos - c[2] < BlockSync.WINDOW_NANOS && (c[0] != piston || c[2] != nanos)) {
            c[0] = -1L;
            c[2] = nanos;
        } else if (c == null || c[0] != piston || c[2] != nanos) {
            byKey.put(key, new long[]{piston, before, nanos});
        }
        order.addLast(new Entry(world, key, nanos));
    }

    /** The piston key that alone moved this cell in the window, -1 if several, {@link Long#MIN_VALUE} if none. */
    long piston(World world, int x, int y, int z) {
        long[] c = find(world, x, y, z);
        return c == null ? Long.MIN_VALUE : c[0];
    }

    /** The cell's state before the move ({@link #piston} must have found it). */
    int before(World world, int x, int y, int z) {
        return (int) find(world, x, y, z)[1];
    }

    private long[] find(World world, int x, int y, int z) {
        if (cells.isEmpty()) {
            return null;
        }
        Map<Long, long[]> byKey = cells.get(world.getUID());
        return byKey == null ? null : byKey.get(key(x, y, z));
    }

    void prune(long now) {
        Entry e;
        while ((e = order.peekFirst()) != null && now - e.nanos >= BlockSync.WINDOW_NANOS) {
            order.pollFirst();
            Map<Long, long[]> byKey = cells.get(e.world);
            long[] c = byKey == null ? null : byKey.get(e.key);
            if (c != null && now - c[2] >= BlockSync.WINDOW_NANOS) {
                byKey.remove(e.key);
                if (byKey.isEmpty()) {
                    cells.remove(e.world);
                }
            }
        }
    }

    static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    static int keyX(long key) {
        return (int) (key >> 38);
    }

    static int keyY(long key) {
        return (int) (key << 26 >> 52);
    }

    static int keyZ(long key) {
        return (int) (key << 38 >> 38);
    }
}
