package com.rajozost.anticheat.core.blocks;

/** A cell or a 16-block section in one {@code long}, as Minecraft packs a position: 26 bits x, 12 bits y, 26 bits z. */
final class BlockKeys {

    private BlockKeys() {
    }

    static long key(int x, int y, int z) {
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

    /** The cell's place in its section's array, as {@code ChunkSection} orders it. */
    static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }
}
