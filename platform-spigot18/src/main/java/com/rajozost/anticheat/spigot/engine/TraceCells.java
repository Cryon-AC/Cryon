package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.movement.BlockTable;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The server's blocks as a player's trace names them ({@code ConnectionEvents.traceBlock}): up to four chunks at a time,
 * looked up on the main thread and read there or on a drain lane while it waits.
 */
public interface TraceCells {

    int lowest();

    int highest();

    /** What the states are, or null for 1.8's own. */
    BlockTable table();

    /** Before the {@link #column}s around this player, whose client is {@code shown} the blocks (null on 1.8.8). */
    void enter(Player player, PacketBlocks shown);

    /** Chunk {@code i} (0 to 3), never loaded for this: false if it is not. */
    boolean column(int i, World world, int chunkX, int chunkZ);

    /** The block there, in chunk {@code i}: never negative. */
    int state(int i, int x, int y, int z);

    /** Holds no chunk any longer. */
    void leave();
}
