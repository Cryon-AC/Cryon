package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.movement.BlockTable;
import org.bukkit.entity.Player;

/**
 * A modern server's own blocks, for the packets that name them ({@code BlockFeed}): its state ids, the world as it is
 * now and what the held item does to it. States are those of {@link #table()}. Network threads, but for
 * {@link #reader}.
 */
public interface PacketBlocks {

    /** The item sets no block. */
    int NOTHING = -2;
    /** The item sets a door: which state is not known, and the cell above gets the other half. */
    int DOOR = -3;

    BlockTable table();

    /** The world for one drain lane. */
    WorldBlocks reader();

    /** The state for a block state id of the server's protocol. */
    int state(int id);

    /** The state in the player's world, {@code BlockStates.UNKNOWN} if the chunk is not loaded. */
    int at(Object bukkitPlayer, int x, int y, int z);

    /** True if the cell changed and no client was sent it yet; also if that cannot be told at the moment. */
    boolean unsent(Object bukkitPlayer, int x, int y, int z);

    /**
     * True if the server holds packets for the player back, or that cannot be told: they wait for a chunk's data in
     * front of them, and no network thread has them yet. Main thread.
     */
    boolean holdsBack(Player player);

    /** Sends the player the block that is there. Main thread. */
    void sendAgain(Player player, int x, int y, int z);

    /** What a client leaves in a cell where it breaks the block: air, or the water that was in it. */
    int remains(int state);

    /** True for the block id (not a state's) of a piston, whose blocks the client moves itself. */
    boolean piston(int blockId);

    /**
     * What the item in the slot ({@code ServerEngine.heldItem}) places when it is used on a block: a state, {@code
     * BlockStates.UNKNOWN} if the block has several, {@link #DOOR} or {@link #NOTHING}.
     */
    int placedBy(Object bukkitPlayer, int slot);

    /** What the item turns the clicked block itself into (a water bottle: mud), or {@link #NOTHING}. */
    int turnedBy(Object bukkitPlayer, int slot);

    /**
     * What the item sets where the crosshair is when it is used by itself: the fluid of a bucket, air for an empty one,
     * a lily pad above the water; or {@link #NOTHING}.
     */
    int pouredBy(Object bukkitPlayer, int slot);
}
