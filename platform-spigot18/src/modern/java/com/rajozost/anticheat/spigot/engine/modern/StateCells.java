package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import com.rajozost.anticheat.spigot.engine.WorldBlocks;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** The {@link BlockTable}'s states, as the player's client is shown them. */
final class StateCells implements TraceCells {

    /** No dimension reaches further, and nothing is there but air. */
    private static final int FURTHEST = 2047;

    private final PacketBlocks blocks;
    private final WorldBlocks world;

    StateCells(PacketBlocks blocks) {
        this.blocks = blocks;
        world = blocks.reader();
    }

    @Override
    public int lowest() {
        return -FURTHEST;
    }

    @Override
    public int highest() {
        return FURTHEST;
    }

    @Override
    public BlockTable table() {
        return blocks.table();
    }

    @Override
    public void enter(Player player, PacketBlocks shown) {
        world.begin();
        world.enter(player, shown);
    }

    @Override
    public boolean column(int i, World in, int chunkX, int chunkZ) {
        return in.isChunkLoaded(chunkX, chunkZ);
    }

    @Override
    public int state(int i, int x, int y, int z) {
        int state = world.state(x, y, z);
        return state == BlockStates.UNKNOWN ? ConnectionEvents.STATE_UNKNOWN : state;
    }

    @Override
    public void leave() {
        world.begin();
    }
}
