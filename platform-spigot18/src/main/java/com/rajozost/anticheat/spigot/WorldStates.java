package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.World;

/** {@link BlockSync.WorldStates} for one world, main thread; reused for every session. */
final class WorldStates implements BlockSync.WorldStates {

    private final NumericBlocks numbers;
    World world;

    WorldStates(NumericBlocks numbers) {
        this.numbers = numbers;
    }

    @Override
    public int state(int x, int y, int z) {
        if (y < 0 || y > 255 || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return -1;
        }
        return numbers.id(world, x, y, z) << 4 | numbers.data(world, x, y, z);
    }
}
