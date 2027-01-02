package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import org.bukkit.World;

import java.util.Arrays;
import java.util.UUID;

/**
 * The blocks of the worlds nobody sees through, for one drain lane of {@link SightService}. The viewers of a tick ask for
 * mostly the same blocks, and most are air: that a block hides something is kept for the tick, that it does not for
 * {@link #OPEN_TICKS} (a wall built there hides somebody a little later, which does no harm). A table, where a later
 * block may take the place of another.
 */
final class OpaqueBlocks implements BlockView {

    private static final int BITS = 14;
    private static final int OPEN_TICKS = 40;

    private final PlayerTracker server;
    private final long[] keys = new long[1 << BITS];
    /** The first tick the answer holds no more. */
    private final int[] until = new int[1 << BITS];
    private final boolean[] solid = new boolean[1 << BITS];
    private World world;
    private boolean old;
    /** Tells the blocks of one world from another's. */
    private long salt;
    private int tick;
    private long open;

    OpaqueBlocks(PlayerTracker server) {
        this.server = server;
    }

    /**
     * From here on the blocks of {@code world}, where the one at {@code open} ({@link #place}) hides nothing; {@code old}:
     * as a 1.8 client has them on a modern server.
     */
    void use(World world, boolean old, long open) {
        this.open = open;
        if (this.world != world || this.old != old) {
            this.world = world;
            this.old = old;
            UUID id = world.getUID();
            salt = id.getMostSignificantBits() ^ (old ? ~id.getLeastSignificantBits() : id.getLeastSignificantBits());
        }
    }

    /** The blocks may have changed. */
    void nextTick() {
        world = null;
        if (++tick < 0) {
            tick = 0;
            Arrays.fill(until, 0);
        }
    }

    /** One number per block of a world. */
    static long place(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        long place = place(x, y, z);
        if (place == open) {
            return false;
        }
        long key = place ^ salt;
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 64 - BITS);
        if (keys[slot] != key || tick >= until[slot]) {
            boolean opaque = server.opaque(world, x, y, z, old);
            keys[slot] = key;
            solid[slot] = opaque;
            // Not all in the same tick: the lower bits of the place spread them.
            until[slot] = tick + (opaque ? 1 : OPEN_TICKS + (slot & 31));
        }
        return solid[slot];
    }
}
