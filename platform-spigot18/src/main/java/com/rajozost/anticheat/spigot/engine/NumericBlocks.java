package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.movement.BlockShapes;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.ItemStack;

/**
 * A server's blocks and items in the numbers of 1.8, as a 1.8 client is sent them. Main thread, or a drain lane while
 * that waits.
 */
public interface NumericBlocks {

    /** The block's id; its chunk is loaded. */
    int id(World world, int x, int y, int z);

    /** Its data; its chunk is loaded. */
    int data(World world, int x, int y, int z);

    int id(Block block);

    int data(Block block);

    /** {@code id << 4 | data} of a block that was there. */
    int state(BlockState was);

    /** The item's id, 0 for null. */
    int item(ItemStack item);

    /** {@link ServerEngine#baitState}: a full cube that does not fall. */
    static int bait(int block) {
        return block != SAND && block != GRAVEL && BlockShapes.fullCube(block) ? block << 4 : -1;
    }

    int SAND = 12;
    int GRAVEL = 13;
}
