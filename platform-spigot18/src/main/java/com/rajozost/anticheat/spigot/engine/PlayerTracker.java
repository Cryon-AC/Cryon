package com.rajozost.anticheat.spigot.engine;

import org.bukkit.entity.Player;

/** The server's own list of who is sent which player. Main thread. */
public interface PlayerTracker {

    /** Told where the packets about a player have left it, before it is spawned again. */
    interface Last {
        /** 1/32 blocks. */
        void at(int x, int y, int z);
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
}
