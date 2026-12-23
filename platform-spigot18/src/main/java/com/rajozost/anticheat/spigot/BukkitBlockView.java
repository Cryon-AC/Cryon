package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.check.wall.RayShapes;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.EnumSet;
import java.util.Set;

/**
 * WallA's view of one player's world, main thread only. A block counts as a wall only if it is a type whose 1.8.9
 * ray-trace box is the whole block in every state, its chunk is loaded on the server, the client certainly held it at
 * the attack ({@link BlockSync#held}), and no block event touched it recently ({@link BlockChangeListener}). WallD also asks
 * the {@link RayShapes} of other blocks under the same rules (a door: both halves).
 */
final class BukkitBlockView implements BlockView {

    /**
     * Full cubes for the 1.8.9 mouse-over ray trace in every state: opaque ones, and the ones a player can see through
     * but whose box still stops the ray ({@code Block.collisionRayTrace} with full bounds), glass, stained glass,
     * leaves, ice and mob spawners. Left out on purpose: anything with a smaller or state-dependent box (slabs, stairs,
     * soil, soul sand, chests, pistons, snow layers, cactus, panes, fences), blocks a player cannot see (barrier), and
     * blocks some clients render or trace differently (slime, beacon). Every one is a full outline on 1.9-1.21.11 too
     * (no {@code getBoundingBox}/{@code getShape} of its own in the decompiled clients).
     */
    private static final Set<Material> FULL_CUBES = EnumSet.of(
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
            Material.COAL_BLOCK, Material.HAY_BLOCK, Material.PRISMARINE,
            Material.GLASS, Material.STAINED_GLASS, Material.LEAVES, Material.LEAVES_2, Material.ICE,
            Material.MOB_SPAWNER);

    /** {@link #FULL_CUBES} by legacy block id: no {@code Block} object per lookup. */
    private static final boolean[] FULL_CUBE_IDS = new boolean[4096];

    static {
        fillIds();
    }

    @SuppressWarnings("deprecation")
    private static void fillIds() {
        for (Material m : FULL_CUBES) {
            FULL_CUBE_IDS[m.getId()] = true;
        }
    }

    /** A legacy block id of {@link #FULL_CUBES}: a full cube in every state. */
    static boolean fullCube(int id) {
        return id >= 0 && id < FULL_CUBE_IDS.length && FULL_CUBE_IDS[id];
    }

    private final RecentChanges recent;
    private World world;
    private BlockSync sync;
    private int protocol;
    private int links;
    private long now;

    BukkitBlockView(RecentChanges recent) {
        this.recent = recent;
    }

    /**
     * Points the view at one player's world and client state for the attacks drained now. {@code protocol}: the client's
     * ({@code Session.protocol}), whose release's outlines {@link #rayShape} answers with; {@code links}: what the
     * ViaVersion that translates it joins for 1.13+ ({@link RayShapes#LINKS_ALL}).
     */
    void use(World world, BlockSync sync, int protocol, int links, long now) {
        this.world = world;
        this.sync = sync;
        this.protocol = protocol;
        this.links = links;
        this.now = now;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean solid(int x, int y, int z, long ackedSequence) {
        // Never load a chunk from here, and test the cheap, usually false conditions first.
        if (y < 0 || y > 255 || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return false;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        if (id < 0 || id >= FULL_CUBE_IDS.length || !FULL_CUBE_IDS[id]) {
            return false;
        }
        return settled(x, y, z, id, ackedSequence);
    }

    @Override
    public boolean shapes() {
        return true;
    }

    /**
     * The block's ray shape. Only blocks with a data-dependent shape cost a {@code Block} object (Bukkit 1.8 has no
     * other way to read the data); the caller asks once per block and attack ({@code BlockCache}).
     */
    @Override
    @SuppressWarnings("deprecation")
    public int rayShape(int x, int y, int z, long ackedSequence) {
        if (y < 0 || y > 255 || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return RayShapes.NONE;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        if (!RayShapes.shaped(id)) {
            return RayShapes.NONE;
        }
        int shape;
        if (RayShapes.door(id)) {
            int data = world.getBlockAt(x, y, z).getData() & 0xF;
            int oy = (data & 8) != 0 ? y - 1 : y + 1;
            if (oy < 0 || oy > 255 || world.getBlockTypeIdAt(x, oy, z) != id
                    || !settled(x, oy, z, id, ackedSequence)) {
                return RayShapes.NONE;
            }
            shape = RayShapes.door(id << 4 | data, id << 4 | (world.getBlockAt(x, oy, z).getData() & 0xF), protocol,
                    links);
        } else if (RayShapes.connects(id)) {
            // Fences, panes and walls reach towards the neighbours they connect to.
            shape = RayShapes.connected(id << 4, neighbour(x, y, z - 1, ackedSequence),
                    neighbour(x, y, z + 1, ackedSequence), neighbour(x - 1, y, z, ackedSequence),
                    neighbour(x + 1, y, z, ackedSequence), protocol, links);
        } else if (RayShapes.stair(id) && Protocols.newerThan18(protocol)) {
            int data = world.getBlockAt(x, y, z).getData() & 0xF;
            shape = RayShapes.stairs(id << 4 | data, neighbour(x + RayShapes.stairAhead(data, false), y,
                    z + RayShapes.stairAhead(data, true), ackedSequence), protocol);
        } else if (RayShapes.gate(id) && Protocols.newerThan18(protocol)) {
            int data = world.getBlockAt(x, y, z).getData() & 0xF;
            int dx = 1 - (data & 1);
            int dz = data & 1;
            shape = RayShapes.gate(id << 4 | data, neighbour(x - dx, y, z - dz, ackedSequence),
                    neighbour(x + dx, y, z + dz, ackedSequence), protocol);
        } else if (RayShapes.dataMatters(id, protocol)) {
            shape = RayShapes.shape(id << 4 | (world.getBlockAt(x, y, z).getData() & 0xF), protocol);
        } else {
            shape = RayShapes.shape(id << 4, protocol);
        }
        return shape != RayShapes.NONE && settled(x, y, z, id, ackedSequence) ? shape : RayShapes.NONE;
    }

    @Override
    @SuppressWarnings("deprecation")
    public int type(int x, int y, int z, long ackedSequence) {
        if (y < 0 || y > 255) {
            return 0;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return -1;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        return settled(x, y, z, id, ackedSequence) ? id : -1;
    }

    /**
     * A neighbour's state ({@code id << 4 | data}; the data only where {@link RayShapes#linkData} needs it), or -1 if
     * the client may hold another block there.
     */
    @SuppressWarnings("deprecation")
    private int neighbour(int x, int y, int z, long ackedSequence) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return -1;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        if (!settled(x, y, z, id, ackedSequence)) {
            return -1;
        }
        return RayShapes.linkData(id, protocol) ? id << 4 | (world.getBlockAt(x, y, z).getData() & 0xF) : id << 4;
    }

    /**
     * The client certainly held the block {@code id} the world holds: nothing changed it lately and the server has sent
     * it ({@link RecentChanges#unsent}), but the client may have clicked it or started to dig it
     * ({@link BlockSync#held}); a cheat that keeps clicking a wall is still judged on it.
     */
    private boolean settled(int x, int y, int z, int id, long ackedSequence) {
        return sync.held(x, y, z, id, ackedSequence, now) && !recent.changed(world, x, y, z, now)
                && !recent.unsent(x, y, z);
    }
}
