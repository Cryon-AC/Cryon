package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.Material;
import org.bukkit.World;

import java.lang.reflect.Method;
import java.util.Arrays;

/** What AutoMineA's bait reads of a modern server's blocks: which of them it may show, and where there is air. */
final class BaitBlocks {

    /** By {@link ServerBlocks#block}: its usual state's id, -1 for one that is no whole block or falls. */
    private final int[] usual;
    private final int caveAir;
    private final int voidAir;

    BaitBlocks() throws ReflectiveOperationException {
        Method blockOf = Class.forName("org.bukkit.craftbukkit.util.CraftMagicNumbers").getMethod("getBlock",
                Material.class);
        usual = new int[ServerBlocks.block(ServerBlocks.STATES.length - 1) + 1];
        Arrays.fill(usual, -1);
        for (Material m : Material.values()) {
            if (!m.isLegacy() && m.isBlock() && m.isOccluding() && !m.hasGravity()) {
                int id = ServerBlockReader.usual(blockOf.invoke(null, m));
                usual[ServerBlocks.block(id)] = id;
            }
        }
        caveAir = ServerBlockReader.usual(blockOf.invoke(null, Material.CAVE_AIR));
        voidAir = ServerBlockReader.usual(blockOf.invoke(null, Material.VOID_AIR));
    }

    /** The block's usual state id, -1 if the bait may not be one. */
    int usual(int block) {
        return block < 0 || block >= usual.length ? -1 : usual[block];
    }

    /** The id of the air there, -1 for any other block, outside the world and in a chunk that is not loaded. */
    int air(World world, int x, int y, int z) {
        Object[] sections = y < world.getMinHeight() || y >= world.getMaxHeight() ? null
                : ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
        if (sections == null) {
            return -1;
        }
        int id = ServerBlocks.id(sections, world.getMinHeight() >> 4, x, y, z);
        return id == 0 || id == caveAir || id == voidAir ? id : -1;
    }
}
