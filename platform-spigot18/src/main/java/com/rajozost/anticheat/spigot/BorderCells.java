package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.util.Stamps;
import java.util.Map;
import java.util.WeakHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;

/**
 * The world border as the 1.8.9 client collides with it. {@code World.getCollidingBoundingBoxes} gives every block
 * outside the border a stone box for an entity that is inside it ({@code World.isInsideBorder}, with one block of
 * hysteresis), so the border is a wall the client walks into. Main thread; each world's border is read at most once per
 * server tick.
 */
final class BorderCells {

    /** After the size or the centre changed, the client's border may still be moving (it lerps on its own clock). */
    private static final long MOVING_NANOS = 3_000_000_000L;
    private static final long REFRESH_NANOS = 50_000_000L;

    /** One world's border as last read. */
    private static final class Bounds {
        private long readNanos;
        /** NaN until the first read. */
        private double size = Double.NaN;
        private double centerX;
        private double centerZ;
        private long changedNanos = Stamps.NEVER;
        private double minX;
        private double maxX;
        private double minZ;
        private double maxZ;
    }

    /** Per world, since one lane's players are in several each tick; weak, since worlds come and go with the matches. */
    private final Map<World, Bounds> worlds = new WeakHashMap<>();
    /** The world asked about last, and its bounds. */
    private World world;
    private Bounds bounds;

    private Bounds refresh(World w, long now) {
        if (w != world) {
            bounds = worlds.get(w);
            if (bounds == null) {
                bounds = new Bounds();
                worlds.put(w, bounds);
            }
            world = w;
        }
        Bounds b = bounds;
        boolean known = !Double.isNaN(b.size);
        if (known && now - b.readNanos < REFRESH_NANOS) {
            return b;
        }
        WorldBorder border = w.getWorldBorder();
        double s = border.getSize();
        Location c = border.getCenter();
        if (s != b.size || c.getX() != b.centerX || c.getZ() != b.centerZ) {
            if (known) {
                b.changedNanos = now;
            }
            b.size = s;
            b.centerX = c.getX();
            b.centerZ = c.getZ();
            b.minX = b.centerX - s / 2.0D;
            b.maxX = b.centerX + s / 2.0D;
            b.minZ = b.centerZ - s / 2.0D;
            b.maxZ = b.centerZ + s / 2.0D;
        }
        b.readNanos = now;
        return b;
    }

    /** {@code WorldBorder.contains(BlockPos)}: the block column lies inside the border. */
    boolean inside(World w, int x, int z, long now) {
        Bounds b = refresh(w, now);
        return x + 1 > b.minX && x < b.maxX && z + 1 > b.minZ && z < b.maxZ;
    }

    /**
     * The border is still (not resized or moved in the last 3 s) and the position lies inside it: the client counts the
     * player inside, so blocks outside the border are stone to it. A player can only get outside by a teleport or a
     * border that moves; the caller treats those cases as unknown.
     */
    boolean walled(World w, double x, double z, long now) {
        Bounds b = refresh(w, now);
        return !Stamps.within(b.changedNanos, now, MOVING_NANOS)
                && x > b.minX && x < b.maxX && z > b.minZ && z < b.maxZ;
    }
}
