package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.spigot.engine.UnsentBlocks;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * One 1.8.8 world's own blocks for {@link WorldBlocks}: {@code ChunkSection}'s array of {@code id << 4 | data}, read in
 * place, and what the world has yet to send ({@link DirtyChunks}). Main thread.
 */
final class NmsSections implements WorldBlocks.Source, UnsentBlocks {

    private final World world;
    private final DirtyChunks dirty;
    private final Object handle;
    private final MethodHandle chunk;
    private final MethodHandle chunkSections;
    private final MethodHandle ids;
    /** The chunk looked up last. */
    private int chunkX;
    private int chunkZ;
    private Object[] sections;
    private boolean looked;
    /** Unsent blocks, by chunk and place in it: y, z, x from the high bits. */
    private long[] chunks = new long[64];
    private int[] cells = new int[64];
    private int count;
    private long[] wholeChunks = new long[8];
    private int[] wholeMasks = new int[8];
    private int wholeCount;

    private NmsSections(World world, DirtyChunks dirty) throws ReflectiveOperationException {
        this.world = world;
        this.dirty = dirty;
        Method getHandle = world.getClass().getMethod("getHandle");
        getHandle.setAccessible(true);
        handle = getHandle.invoke(world);
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Method loaded = handle.getClass().getMethod("getChunkIfLoaded", int.class, int.class);
        chunk = lookup.unreflect(loaded).asType(MethodType.methodType(Object.class, Object.class, int.class, int.class));
        Method all = loaded.getReturnType().getMethod("getSections");
        chunkSections = lookup.unreflect(all).asType(MethodType.methodType(Object[].class, Object.class));
        Method idArray = all.getReturnType().getComponentType().getMethod("getIdArray");
        ids = lookup.unreflect(idArray).asType(MethodType.methodType(char[].class, Object.class));
    }

    /** Null on a server without these methods. */
    static NmsSections of(World world, DirtyChunks dirty) {
        try {
            return new NmsSections(world, dirty);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Bukkit.getLogger().warning("[Cryon] This server's chunk sections cannot be read (" + e + ").");
            return null;
        }
    }

    @Override
    public void begin() {
        looked = false;
        count = 0;
        wholeCount = 0;
        dirty.read(world, this);
    }

    @Override
    public char[] section(int x, int y, int z) {
        try {
            if (!looked || x != chunkX || z != chunkZ) {
                Object c = (Object) chunk.invokeExact(handle, x, z);
                sections = c == null ? null : (Object[]) chunkSections.invokeExact(c);
                chunkX = x;
                chunkZ = z;
                looked = true;
            }
            if (sections == null) {
                return null;
            }
            Object section = sections[y];
            return section == null ? WorldBlocks.EMPTY : (char[]) ids.invokeExact(section);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int unsent(int x, int y, int z, short[] out) {
        long key = key(x, z);
        for (int i = 0; i < wholeCount; i++) {
            if (wholeChunks[i] == key && (wholeMasks[i] >> y & 1) != 0) {
                return WorldBlocks.ANY;
            }
        }
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (chunks[i] == key && cells[i] >> 12 == y) {
                out[n++] = (short) (cells[i] & 4095);
            }
        }
        return n;
    }

    @Override
    public void block(int x, int y, int z) {
        if (count == chunks.length) {
            chunks = Arrays.copyOf(chunks, 2 * count);
            cells = Arrays.copyOf(cells, 2 * count);
        }
        chunks[count] = key(x >> 4, z >> 4);
        cells[count++] = y << 8 | (z & 15) << 4 | x & 15;
    }

    @Override
    public void sections(int x, int z, int mask) {
        if (wholeCount == wholeChunks.length) {
            wholeChunks = Arrays.copyOf(wholeChunks, 2 * wholeCount);
            wholeMasks = Arrays.copyOf(wholeMasks, 2 * wholeCount);
        }
        wholeChunks[wholeCount] = key(x, z);
        wholeMasks[wholeCount++] = mask;
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }
}
