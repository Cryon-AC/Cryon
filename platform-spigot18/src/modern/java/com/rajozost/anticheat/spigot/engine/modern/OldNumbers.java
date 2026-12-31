package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.ItemStack;

/** This server's blocks and items as a 1.8 client is shown them. */
final class OldNumbers implements NumericBlocks {

    /** By the server's block states: {@code id << 4 | data}. */
    private final char[] blocks;
    private final OldItems items;

    OldNumbers(char[] blocks, OldItems items) {
        this.blocks = blocks;
        this.items = items;
    }

    /** {@code id << 4 | data}, -1 if its chunk is not loaded. */
    int state(World world, int x, int y, int z) {
        Object[] sections = ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
        return sections == null ? -1 : blocks[ServerBlocks.id(sections, world.getMinHeight() >> 4, x, y, z)];
    }

    @Override
    public int id(World world, int x, int y, int z) {
        return Math.max(0, state(world, x, y, z)) >> 4;
    }

    @Override
    public int data(World world, int x, int y, int z) {
        return Math.max(0, state(world, x, y, z)) & 0xF;
    }

    @Override
    public int id(Block block) {
        return id(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    @Override
    public int data(Block block) {
        return data(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    @Override
    public int state(BlockState was) {
        return blocks[ServerBlocks.id(was.getBlockData())];
    }

    @Override
    public int item(ItemStack item) {
        return items.of(item) >>> 16;
    }
}
