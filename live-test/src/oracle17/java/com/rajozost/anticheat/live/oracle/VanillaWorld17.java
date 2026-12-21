package com.rajozost.anticheat.live.oracle;

import net.minecraft.block.Block;
import net.minecraft.command.IEntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Blocks;
import net.minecraft.profiler.Profiler;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.ISaveHandler;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A vanilla 1.7.10 world in memory, as a client holds one ({@code isRemote}): every chunk exists and is loaded;
 * blocks are only what {@link #set} placed, air elsewhere. No save handler (a stub that answers null).
 */
final class VanillaWorld17 extends World {

    /** Filled lazily: {@code World}'s constructor asks for the chunk provider before this class's fields exist. */
    private Map<Long, Chunk> chunks;

    VanillaWorld17() {
        super((ISaveHandler) Proxy.newProxyInstance(VanillaWorld17.class.getClassLoader(),
                        new Class<?>[]{ISaveHandler.class}, (proxy, m, a) -> null), "oracle",
                settings(),
                WorldProvider.getProviderForDimension(0), new Profiler());
        isRemote = true;
    }

    /**
     * Survival on a flat world. {@code WorldSettings.GameType} is built by reflection: the renamed jar has no
     * inner-class attributes, so javac cannot name it.
     */
    private static WorldSettings settings() {
        try {
            Class<?> gameType = Class.forName("net.minecraft.world.WorldSettings$GameType");
            Object survival = gameType.getField("SURVIVAL").get(null);
            return WorldSettings.class.getConstructor(long.class, gameType, boolean.class, boolean.class,
                    WorldType.class).newInstance(0L, survival, false, false, WorldType.FLAT);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Places {@code id:meta} (1.7 ids) straight into the chunk section: no block updates, no light. An id 1.7.10 has
     * no block for becomes stone. Returns the block's id.
     */
    int set(int x, int y, int z, int id, int meta) {
        Block block = Block.getBlockById(id);
        if (id != 0 && block == Blocks.air) {
            block = Blocks.stone;
            meta = 0;
        }
        Chunk chunk = chunkProvider.provideChunk(x >> 4, z >> 4);
        ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
        ExtendedBlockStorage section = sections[y >> 4];
        if (section == null) {
            section = new ExtendedBlockStorage(y >> 4 << 4, true);
            sections[y >> 4] = section;
        }
        section.func_150818_a(x & 15, y & 15, z & 15, block);
        section.setExtBlockMetadata(x & 15, y & 15, z & 15, meta);
        return Block.getIdFromBlock(block);
    }

    private Map<Long, Chunk> chunks() {
        if (chunks == null) {
            chunks = new HashMap<>();
        }
        return chunks;
    }

    @Override
    protected IChunkProvider createChunkProvider() {
        final World world = this;
        return new IChunkProvider() {
            @Override
            public boolean chunkExists(int x, int z) {
                return true;
            }

            @Override
            public Chunk provideChunk(int x, int z) {
                long key = (long) x << 32 ^ (z & 0xFFFFFFFFL);
                Chunk c = chunks().get(key);
                if (c == null) {
                    c = new Chunk(world, x, z);
                    // Marks it loaded, which the client's gravity checks (moveEntityWithHeading).
                    c.isChunkLoaded = true;
                    chunks().put(key, c);
                }
                return c;
            }

            @Override
            public Chunk loadChunk(int x, int z) {
                return provideChunk(x, z);
            }

            @Override
            public void populate(IChunkProvider p, int x, int z) {
            }

            @Override
            public boolean saveChunks(boolean all, IProgressUpdate u) {
                return true;
            }

            @Override
            public boolean unloadQueuedChunks() {
                return false;
            }

            @Override
            public boolean canSave() {
                return false;
            }

            @Override
            public String makeString() {
                return "oracle";
            }

            @Override
            public List getPossibleCreatures(EnumCreatureType t, int x, int y, int z) {
                return Collections.emptyList();
            }

            @Override
            public ChunkPosition func_147416_a(World w, String s, int x, int y, int z) {
                return null;
            }

            @Override
            public int getLoadedChunkCount() {
                return chunks().size();
            }

            @Override
            public void recreateStructures(int x, int z) {
            }

            @Override
            public void saveExtraData() {
            }
        };
    }

    /**
     * The one entity {@code getEntitiesWithinAABBExcludingEntity} finds (the oracle's player is not in the chunk's
     * entity lists): what a {@code TileEntityPiston} pushes. Vanilla's test: the entity's box intersects the query,
     * the asking entity excluded.
     */
    Entity pushable;

    @Override
    public List getEntitiesWithinAABBExcludingEntity(Entity except, AxisAlignedBB box, IEntitySelector selector) {
        List<Entity> out = new ArrayList<>(1);
        if (pushable != null && pushable != except && pushable.boundingBox.intersectsWith(box)
                && (selector == null || selector.isEntityApplicable(pushable))) {
            out.add(pushable);
        }
        return out;
    }

    @Override
    protected int func_152379_p() {
        return 4;
    }

    @Override
    public Entity getEntityByID(int id) {
        return null;
    }
}
