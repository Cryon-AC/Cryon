package com.rajozost.anticheat.spigot.engine;

import org.bukkit.World;

/** What XRayA's places read of a server's worlds. Main thread; block ids as a block change names them. */
public interface HiddenRock {

    /** What the client has of the rock in a world before anything is shown to it. */
    enum Cover {
        /** The rock as it is, with or without its ores. */
        PLAIN,
        /** Made-up ores all through it: a place's own sides have to be told, or it looks like any other spot. */
        NOISE,
        /** Made-up ores and holes: one more of them tells nobody anything. */
        USELESS
    }

    /** Read once for a player's places: it may look the settings up. */
    Cover cover(World world);

    /** The lowest and the highest block at which this world's rock may hide the ore. */
    int lowest(World world);

    int highest(World world);

    /** The ore that belongs in this block, -1 if it is not plain rock. */
    int ore(World world, int x, int y, int z);

    /** Whether every block from the one corner to the other is plain rock, no ore among them. */
    boolean solid(World world, int x0, int y0, int z0, int x1, int y1, int z1);

    /** The block that is there, -1 in a chunk that is not loaded. */
    int block(World world, int x, int y, int z);

    int air();
}
