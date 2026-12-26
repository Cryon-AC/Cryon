package com.rajozost.anticheat.core.blocks;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** A server's world: all air until something is set. */
final class TestWorld implements WorldBlocks.Source {

    private final Map<Long, char[]> sections = new HashMap<>();
    private final Set<Long> unsent = new LinkedHashSet<>();
    boolean loaded = true;
    boolean any;

    /** A copy around the origin at y 64. */
    WorldBlocks copy(int tick) {
        WorldBlocks world = new WorldBlocks(this, tick);
        world.near(3, 64, 5);
        return world;
    }

    void set(int x, int y, int z, int state) {
        sections.computeIfAbsent(BlockKeys.key(x >> 4, y >> 4, z >> 4), k -> new char[4096])[BlockKeys.index(x, y, z)] =
                (char) state;
    }

    void setUnsent(int x, int y, int z, int state) {
        set(x, y, z, state);
        unsent.add(BlockKeys.key(x, y, z));
    }

    void sendAll() {
        unsent.clear();
    }

    @Override
    public char[] section(int x, int y, int z) {
        return loaded ? sections.getOrDefault(BlockKeys.key(x, y, z), WorldBlocks.EMPTY) : null;
    }

    @Override
    public int unsent(int x, int y, int z, short[] out) {
        if (any) {
            return WorldBlocks.ANY;
        }
        int count = 0;
        for (long c : unsent) {
            if (BlockKeys.x(c) >> 4 == x && BlockKeys.y(c) >> 4 == y && BlockKeys.z(c) >> 4 == z) {
                out[count++] = (short) BlockKeys.index(BlockKeys.x(c), BlockKeys.y(c), BlockKeys.z(c));
            }
        }
        return count;
    }
}
