package com.rajozost.anticheat.spigot.engine;

import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * What the server knows for hiding players behind walls: who is sent which player, and through what nobody sees. Main
 * thread, and a drain lane where it says so.
 */
public interface PlayerTracker {

    /** Told where the packets about a player have left it, before it is spawned again. */
    interface Last {
        /** In 1/32 blocks: the server spawns it where it is by now, but counts its next moves from here. */
        void at(int x, int y, int z);

        /** The spawn names the right place itself. */
        void asSent();
    }

    /** How far away the server sends the player from, in blocks on each axis; 0 if it is not tracked now. */
    int range(Player target);

    /** Its fishing hook is out: a client makes the hook only if it has the player. */
    boolean fishing(Player player);

    /**
     * Has the server take the player from the viewer and send it anew, with all it tells of a player that comes into range,
     * and its fishing hook after it.
     * False, and nothing is done, if it does not send it to that viewer now.
     */
    boolean respawn(Player target, Player viewer, Last last);

    /** How fast the player walks, effects included: 1 as vanilla's without any. Main thread or a drain lane. */
    double walk(Player player);

    /** As tall as any player, and moves by walking and jumping: not gliding or swimming. */
    default boolean walks(Player player) {
        return true;
    }

    /**
     * Whether a whole block nobody sees through is there; false if its chunk is not loaded. {@code old}: for a 1.8 client,
     * which a modern server shows other blocks. Main thread or a drain lane.
     */
    boolean opaque(World world, int x, int y, int z, boolean old);
}
