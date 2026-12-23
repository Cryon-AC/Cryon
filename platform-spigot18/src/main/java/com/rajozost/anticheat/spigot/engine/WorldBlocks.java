package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.tracking.ClientBlocks;
import org.bukkit.entity.Player;

/** A modern server's world for one drain lane, while the main thread waits for it ({@link PacketBlocks#reader}). */
public interface WorldBlocks extends ClientBlocks.World {

    /** Before the lane's first player of a tick. */
    void begin();

    /** The blocks are read in this player's world from here on. */
    void enter(Player player);
}
