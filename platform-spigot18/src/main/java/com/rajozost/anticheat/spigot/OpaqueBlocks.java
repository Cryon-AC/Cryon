package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.World;

import java.util.Arrays;

/**
 * The blocks of the worlds nobody sees through, for one drain lane of {@link SightService}. The viewers of a tick ask for
 * mostly the same blocks: an answer is kept for the tick, in a table where a later block may take its place.
 */
final class OpaqueBlocks implements BlockView {

    private static final int BITS = 13;
    /** Nothing is asked under this key: the height of a block has 8 bits, and this one's ninth is set. */
    private static final long NONE = 1L << 8;

    private final NumericBlocks numbers;
    private final long[] keys = new long[1 << BITS];
    private final boolean[] values = new boolean[1 << BITS];
    private World world;

    OpaqueBlocks(NumericBlocks numbers) {
        this.numbers = numbers;
        Arrays.fill(keys, NONE);
    }

    /** From here on the blocks of {@code world}, as they are. */
    void use(World world) {
        if (this.world != world) {
            this.world = world;
            Arrays.fill(keys, NONE);
        }
    }

    /** The blocks may have changed. */
    void nextTick() {
        world = null;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        if (y < 0 || y > 255) {
            return false;
        }
        long key = (x & 0x3FFFFFFL) << 35 | (z & 0x3FFFFFFL) << 9 | y;
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 64 - BITS);
        if (keys[slot] != key) {
            keys[slot] = key;
            values[slot] = world.isChunkLoaded(x >> 4, z >> 4) && BukkitBlockView.opaque(numbers.id(world, x, y, z));
        }
        return values[slot];
    }
}
