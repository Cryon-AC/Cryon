package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.BlockView;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.EnumSet;
import java.util.Set;

/**
 * WallA's view of one player's world, main thread only. A block counts as a wall only if it is an opaque type whose
 * 1.8.9 ray-trace box is the whole block in every state, its chunk is loaded on the server, the client had settled on
 * it at the attack ({@link BlockSync}), and no block event touched it recently ({@link WallService}).
 */
final class BukkitBlockView implements BlockView {

    /**
     * Opaque full cubes for the 1.8.9 mouse-over ray trace in every state. Left out on purpose: anything with a smaller
     * or state-dependent box (slabs, stairs, soil, soul sand, chests, pistons, snow layers, cactus), blocks a player
     * cannot see (barrier), blocks some clients render or trace differently (slime, beacon), and full cubes a player
     * can see through (glass, stained glass, leaves, ice, mob spawner). Those last ones stop the vanilla ray too; WallA
     * keeps to walls nobody can see through, and a stricter check could add them later.
     */
    private static final Set<Material> OPAQUE_CUBES = EnumSet.of(
            Material.STONE, Material.GRASS, Material.DIRT, Material.COBBLESTONE, Material.WOOD, Material.BEDROCK,
            Material.SAND, Material.GRAVEL, Material.GOLD_ORE, Material.IRON_ORE, Material.COAL_ORE, Material.LOG,
            Material.LOG_2, Material.SPONGE, Material.LAPIS_ORE, Material.LAPIS_BLOCK, Material.DISPENSER,
            Material.DROPPER, Material.SANDSTONE, Material.RED_SANDSTONE, Material.NOTE_BLOCK, Material.WOOL,
            Material.GOLD_BLOCK, Material.IRON_BLOCK, Material.DOUBLE_STEP, Material.WOOD_DOUBLE_STEP,
            Material.DOUBLE_STONE_SLAB2, Material.BRICK, Material.TNT, Material.BOOKSHELF, Material.MOSSY_COBBLESTONE,
            Material.OBSIDIAN, Material.DIAMOND_ORE, Material.DIAMOND_BLOCK, Material.WORKBENCH, Material.FURNACE,
            Material.BURNING_FURNACE, Material.REDSTONE_ORE, Material.GLOWING_REDSTONE_ORE,
            Material.PACKED_ICE, Material.SNOW_BLOCK, Material.CLAY, Material.HARD_CLAY, Material.STAINED_CLAY,
            Material.JUKEBOX, Material.PUMPKIN, Material.JACK_O_LANTERN, Material.MELON_BLOCK, Material.NETHERRACK,
            Material.GLOWSTONE, Material.SEA_LANTERN, Material.MONSTER_EGGS, Material.SMOOTH_BRICK,
            Material.HUGE_MUSHROOM_1, Material.HUGE_MUSHROOM_2, Material.MYCEL, Material.NETHER_BRICK,
            Material.ENDER_STONE, Material.REDSTONE_LAMP_OFF, Material.REDSTONE_LAMP_ON, Material.EMERALD_ORE,
            Material.EMERALD_BLOCK, Material.QUARTZ_ORE, Material.QUARTZ_BLOCK, Material.REDSTONE_BLOCK,
            Material.COAL_BLOCK, Material.HAY_BLOCK, Material.PRISMARINE);

    private final WallService.RecentChanges recent;
    private World world;
    private BlockSync sync;
    private long now;

    BukkitBlockView(WallService.RecentChanges recent) {
        this.recent = recent;
    }

    /** Points the view at one player's world and client state for the attacks drained now. */
    void use(World world, BlockSync sync, long now) {
        this.world = world;
        this.sync = sync;
        this.now = now;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        // Never load a chunk from here, and test the cheap, usually false conditions first.
        if (y < 0 || y > 255 || !world.isChunkLoaded(x >> 4, z >> 4)
                || !OPAQUE_CUBES.contains(world.getBlockAt(x, y, z).getType())) {
            return false;
        }
        return sync.stable(x, y, z, ackedSequence, now) && !recent.changed(world, x, y, z, now);
    }
}
