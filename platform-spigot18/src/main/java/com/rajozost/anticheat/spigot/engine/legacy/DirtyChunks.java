package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.spigot.engine.UnsentBlocks;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;

/**
 * The blocks a 1.8.8 world holds that it has not written to its players yet: {@code PlayerChunkMap} keeps the chunks
 * with changes in a list ({@code e}) until the next world tick's {@code flush} writes them, each with up to 64 changed
 * blocks ({@code x << 12 | z << 8 | y}) or, from the 64th on, the sections it sends whole. Read by reflection, as the
 * API has no such call; a server without these fields is asked once, and says so in its log.
 */
final class DirtyChunks {

    private static final int WHOLE = 64;
    private Method handle;
    private Method chunkMap;
    private Field dirty;
    private Field location;
    private Field chunkX;
    private Field chunkZ;
    private Field blocks;
    private Field count;
    private Field sections;
    private boolean missing;

    /** Main thread. */
    void read(World world, UnsentBlocks into) {
        if (missing) {
            return;
        }
        try {
            if (handle == null) {
                find(world);
            }
            Collection<?> chunks = (Collection<?>) dirty.get(chunkMap.invoke(handle.invoke(world)));
            if (chunks.isEmpty()) {
                return;
            }
            for (Object chunk : chunks) {
                Object at = location.get(chunk);
                int x = chunkX.getInt(at);
                int z = chunkZ.getInt(at);
                int n = count.getInt(chunk);
                if (n >= WHOLE) {
                    into.sections(x, z, sections.getInt(chunk));
                    continue;
                }
                short[] changed = (short[]) blocks.get(chunk);
                for (int i = 0; i < n; i++) {
                    int b = changed[i];
                    into.block((x << 4) + (b >> 12 & 15), b & 255, (z << 4) + (b >> 8 & 15));
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            missing = true;
            Bukkit.getLogger().warning("[Cryon] This server does not tell which changed blocks it has not sent yet (" + e
                    + "): blocks set by a command or a plugin may make a legit move fail for a tick.");
        }
    }

    private void find(World world) throws ReflectiveOperationException {
        Method getHandle = world.getClass().getMethod("getHandle");
        // Public, but opened: no check of the caller on every call.
        getHandle.setAccessible(true);
        chunkMap = getHandle.getReturnType().getMethod("getPlayerChunkMap");
        chunkMap.setAccessible(true);
        Class<?> map = chunkMap.getReturnType();
        dirty = open(map, "e");
        Class<?> chunk = Class.forName(map.getName() + "$PlayerChunk", false, map.getClassLoader());
        location = open(chunk, "location");
        blocks = open(chunk, "dirtyBlocks");
        count = open(chunk, "dirtyCount");
        sections = open(chunk, "f");
        chunkX = open(location.getType(), "x");
        chunkZ = open(location.getType(), "z");
        if (!Collection.class.isAssignableFrom(dirty.getType()) || Modifier.isStatic(dirty.getModifiers())
                || blocks.getType() != short[].class) {
            throw new NoSuchFieldException("e");
        }
        handle = getHandle;
    }

    private static Field open(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
