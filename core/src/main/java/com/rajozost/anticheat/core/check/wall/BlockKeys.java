package com.rajozost.anticheat.core.check.wall;

/**
 * Packed keys: a block as Minecraft packs it (26 bits x, 12 bits y, 26 bits z), a chunk column and a 16-block section.
 */
final class BlockKeys {
    private BlockKeys() {
    }

    static long block(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    static int x(long key) {
        return (int) (key >> 38);
    }

    static int y(long key) {
        return (int) (key << 26 >> 52);
    }

    static int z(long key) {
        return (int) (key << 38 >> 38);
    }

    static long chunk(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /** The section a block is in, packed as a block. */
    static long section(long key) {
        return block(x(key) >> 4, y(key) >> 4, z(key) >> 4);
    }
}
