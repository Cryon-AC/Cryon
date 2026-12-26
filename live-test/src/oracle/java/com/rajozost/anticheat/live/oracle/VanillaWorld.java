package com.rajozost.anticheat.live.oracle;

import net.minecraft.server.BiomeBase;
import net.minecraft.server.Block;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.Chunk;
import net.minecraft.server.ChunkSection;
import net.minecraft.server.EmptyChunk;
import net.minecraft.server.EnumCreatureType;
import net.minecraft.server.IBlockData;
import net.minecraft.server.IChunkProvider;
import net.minecraft.server.IProgressUpdate;
import net.minecraft.server.MethodProfiler;
import net.minecraft.server.World;
import net.minecraft.server.WorldData;
import net.minecraft.server.WorldProvider;
import net.minecraft.server.WorldSettings;
import net.minecraft.server.WorldType;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.Entity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A vanilla 1.8.8 world in memory, as a client holds one ({@code isClientSide}: no block updates, no damage, no
 * server-only entity logic). Every chunk exists and is loaded; blocks are only what {@link #set} placed, air elsewhere.
 */
final class VanillaWorld extends World {

    private final Map<Long, Chunk> chunks = new HashMap<>();

    VanillaWorld() {
        super(null, new WorldData(new WorldSettings(0L, WorldSettings.EnumGamemode.SURVIVAL, false, false,
                WorldType.FLAT), "oracle"), WorldProvider.byDimension(0), new MethodProfiler(), true);
        worldProvider.a(this);
        chunkProvider = k();
    }

    private Chunk blank;

    /**
     * The client's world without that column, or with an empty one of its own. All it does not have are the same
     * {@code ChunkProviderClient.blankChunk}, which keeps what is set in any of them.
     */
    void column(int x, int z, boolean loaded) {
        long key = (long) x << 32 ^ (z & 0xFFFFFFFFL);
        if (loaded) {
            chunks.remove(key);
        } else {
            blank = blank == null ? new EmptyChunk(this, 0, 0) : blank;
            chunks.put(key, blank);
        }
    }

    /**
     * Places {@code id:data} (1.8 ids) straight into the chunk section: no block updates, no light. Returns the state
     * as the client is sent it ({@code id << 4 | meta} of the state the data became), or -1 (nothing placed) for data
     * the block has no state for.
     */
    int set(int x, int y, int z, int id, int data) {
        Block block = Block.getById(id);
        IBlockData state;
        try {
            state = block.fromLegacyData(data);
        } catch (IllegalArgumentException e) {
            return -1;
        }
        Chunk chunk = chunkProvider.getOrCreateChunk(x >> 4, z >> 4);
        ChunkSection[] sections = chunk.getSections();
        ChunkSection section = sections[y >> 4];
        if (section == null) {
            section = new ChunkSection(y >> 4 << 4, true);
            sections[y >> 4] = section;
        }
        section.setType(x & 15, y & 15, z & 15, state);
        return id == 0 ? 0 : id << 4 | block.toLegacyData(state);
    }

    @Override
    protected IChunkProvider k() {
        final World world = this;
        return new IChunkProvider() {
            @Override
            public boolean isChunkLoaded(int x, int z) {
                return true;
            }

            @Override
            public Chunk getOrCreateChunk(int x, int z) {
                long key = (long) x << 32 ^ (z & 0xFFFFFFFFL);
                Chunk c = chunks.get(key);
                if (c == null) {
                    c = new Chunk(world, x, z);
                    // Chunk.onChunkLoad: marks it loaded, which the client's gravity checks (moveEntityWithHeading).
                    c.addEntities();
                    chunks.put(key, c);
                }
                return c;
            }

            @Override
            public Chunk getChunkAt(BlockPosition p) {
                return getOrCreateChunk(p.getX() >> 4, p.getZ() >> 4);
            }

            @Override
            public void getChunkAt(IChunkProvider p, int x, int z) {
            }

            @Override
            public boolean a(IChunkProvider p, Chunk c, int x, int z) {
                return false;
            }

            @Override
            public boolean saveChunks(boolean all, IProgressUpdate u) {
                return true;
            }

            @Override
            public boolean unloadChunks() {
                return false;
            }

            @Override
            public boolean canSave() {
                return false;
            }

            @Override
            public String getName() {
                return "oracle";
            }

            @Override
            public List<BiomeBase.BiomeMeta> getMobsFor(EnumCreatureType t, BlockPosition p) {
                return Collections.emptyList();
            }

            @Override
            public BlockPosition findNearestMapFeature(World w, String s, BlockPosition p) {
                return null;
            }

            @Override
            public int getLoadedChunks() {
                return chunks.size();
            }

            @Override
            public void recreateStructures(Chunk c, int x, int z) {
            }

            @Override
            public void c() {
            }
        };
    }

    /**
     * The one entity {@code getEntities} finds (the oracle's player is not in the chunk's entity lists): what a
     * {@code TileEntityPiston} pushes. Vanilla's test: the entity's box intersects the query, the asking entity
     * excluded, no spectators.
     */
    Entity pushable;
    /** Found as well: the boats and minecarts near the oracle's player. */
    final List<Entity> vehicles = new ArrayList<>();

    @Override
    public List<Entity> getEntities(Entity except, AxisAlignedBB box) {
        List<Entity> out = new ArrayList<>(1);
        if (pushable != null && pushable != except && pushable.getBoundingBox().b(box)) {
            out.add(pushable);
        }
        for (Entity e : vehicles) {
            if (e != except && e.getBoundingBox().b(box)) {
                out.add(e);
            }
        }
        return out;
    }

    @Override
    protected int q() {
        return 4;
    }
}
