package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.World;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** The shared copy of each world's blocks near 1.8 players ({@link WorldBlocks}). Main thread. */
final class WorldCopies {

    private final ServerEngine engine;
    private final Map<World, WorldBlocks> copies = new HashMap<>();
    private int tick;

    WorldCopies(ServerEngine engine) {
        this.engine = engine;
    }

    /** The server's tick that begins now, for {@link Pinger}. */
    int begin() {
        return ++tick;
    }

    /** What the last tick sent, before anything reads it in this one; {@code all} as {@link WorldBlocks#harvest}. */
    void harvest(boolean all) {
        for (Iterator<WorldBlocks> it = copies.values().iterator(); it.hasNext();) {
            WorldBlocks copy = it.next();
            copy.harvest(tick - 1, all);
            if (copy.sections() == 0) {
                it.remove();
            }
        }
    }

    /** The world's copy, or null on a server whose blocks cannot be read like that. */
    WorldBlocks of(World world) {
        WorldBlocks copy = copies.get(world);
        if (copy == null) {
            WorldBlocks.Source source = engine.sections(world);
            if (source == null) {
                return null;
            }
            copy = new WorldBlocks(source, tick - 1);
            copies.put(world, copy);
        }
        return copy;
    }
}
