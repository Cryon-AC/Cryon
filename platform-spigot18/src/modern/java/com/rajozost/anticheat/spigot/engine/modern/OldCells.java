package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Arrays;

/** This server's blocks as a 1.8 client is shown them ({@link OldBlocks}): 1.8's {@code id << 4 | data}. */
final class OldCells implements TraceCells {

    /** By the server's block states. */
    private final char[] blocks;
    private final Object[][] columns = new Object[4][];
    private int minSection;

    OldCells(char[] blocks) {
        this.blocks = blocks;
    }

    @Override
    public int lowest() {
        return 0;
    }

    @Override
    public int highest() {
        return 255;
    }

    @Override
    public BlockTable table() {
        return null;
    }

    @Override
    public void enter(Player player, PacketBlocks shown) {
        minSection = player.getWorld().getMinHeight() >> 4;
    }

    @Override
    public boolean column(int i, World world, int chunkX, int chunkZ) {
        columns[i] = ServerBlocks.sections(ServerBlocks.level(world), chunkX, chunkZ);
        return columns[i] != null;
    }

    @Override
    public int state(int i, int x, int y, int z) {
        return blocks[ServerBlocks.id(columns[i], minSection, x, y, z)];
    }

    @Override
    public void leave() {
        Arrays.fill(columns, null);
    }
}
