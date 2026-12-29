package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import org.bukkit.entity.Player;

/**
 * A modern server's world for one drain lane, while the main thread waits for it ({@link PacketBlocks#reader}), and what
 * the server knows of the player it was entered with.
 */
public interface WorldBlocks extends ClientBlocks.World, ClientWorld.Owner {

    /** Before the lane's first player of a tick. */
    void begin();

    /** The blocks are read in this player's world from here on, as its client is {@code shown} them. */
    void enter(Player player, PacketBlocks shown);
}
