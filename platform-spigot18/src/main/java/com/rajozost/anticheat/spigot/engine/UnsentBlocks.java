package com.rajozost.anticheat.spigot.engine;

/** Takes the blocks {@link ServerEngine#unsentBlocks} finds. */
public interface UnsentBlocks {

    /** The block at x, y, z changed and no client has been sent it. */
    void block(int x, int y, int z);

    /** So may every block in the chunk's 16-high sections whose bits are set in {@code sections} (bit 0: y 0-15). */
    void sections(int chunkX, int chunkZ, int sections);
}
