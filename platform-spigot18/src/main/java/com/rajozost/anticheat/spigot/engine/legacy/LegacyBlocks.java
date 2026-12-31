package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.ItemStack;

/** The numbers Bukkit 1.8 itself names blocks and items by. */
@SuppressWarnings("deprecation")
final class LegacyBlocks implements NumericBlocks {

    @Override
    public int id(World world, int x, int y, int z) {
        return world.getBlockTypeIdAt(x, y, z);
    }

    @Override
    public int data(World world, int x, int y, int z) {
        return world.getBlockAt(x, y, z).getData() & 0xF;
    }

    @Override
    public int id(Block block) {
        return block.getTypeId();
    }

    @Override
    public int data(Block block) {
        return block.getData() & 0xF;
    }

    @Override
    public int state(BlockState was) {
        return was.getTypeId() << 4 | was.getRawData() & 0xF;
    }

    @Override
    public int item(ItemStack item) {
        return item == null ? 0 : item.getTypeId();
    }
}
