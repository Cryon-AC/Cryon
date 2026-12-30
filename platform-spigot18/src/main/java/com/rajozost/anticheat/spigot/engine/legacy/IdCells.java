package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import java.util.Arrays;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

/** 1.8.8's {@code id << 4 | data}. */
public final class IdCells implements TraceCells {

    private final Chunk[] chunks = new Chunk[4];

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
    }

    @Override
    public boolean column(int i, World world, int chunkX, int chunkZ) {
        chunks[i] = world.isChunkLoaded(chunkX, chunkZ) ? world.getChunkAt(chunkX, chunkZ) : null;
        return chunks[i] != null;
    }

    @Override
    @SuppressWarnings("deprecation") // 1.8 sends id << 4 | data; Bukkit 1.8 still names blocks by both
    public int state(int i, int x, int y, int z) {
        // The same block World.getBlockAt gives (CraftWorld looks the chunk up again for every call).
        Block b = chunks[i].getBlock(x & 15, y, z & 15);
        return b.getTypeId() << 4 | (b.getData() & 0xF);
    }

    @Override
    public void leave() {
        Arrays.fill(chunks, null);
    }
}
