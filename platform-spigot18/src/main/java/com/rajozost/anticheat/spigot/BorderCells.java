package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.util.Stamps;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;

/**
 * The world border as the 1.8.9 client collides with it. {@code World.getCollidingBoundingBoxes} gives every block
 * outside the border a stone box for an entity that is inside it ({@code World.isInsideBorder}, with one block of
 * hysteresis), so the border is a wall the client walks into. Main thread; bounds read at most once per server tick.
 */
final class BorderCells {

    /** After the size changed, the client's border may still be moving (it lerps on its own clock). */
    private static final long MOVING_NANOS = 3_000_000_000L;
    private static final long REFRESH_NANOS = 50_000_000L;

    private World world;
    private long readNanos;
    private double size = Double.NaN;
    private long changedNanos = Stamps.NEVER;
    private double minX;
    private double maxX;
    private double minZ;
    private double maxZ;

    private void refresh(World w, long now) {
        if (w == world && now - readNanos < REFRESH_NANOS) {
            return;
        }
        WorldBorder border = w.getWorldBorder();
        double s = border.getSize();
        if (w != world || s != size) {
            if (w == world) {
                changedNanos = now;
            }
            Location c = border.getCenter();
            minX = c.getX() - s / 2.0D;
            maxX = c.getX() + s / 2.0D;
            minZ = c.getZ() - s / 2.0D;
            maxZ = c.getZ() + s / 2.0D;
            size = s;
            world = w;
        }
        readNanos = now;
    }

    /** {@code WorldBorder.contains(BlockPos)}: the block column lies inside the border. */
    boolean inside(World w, int x, int z, long now) {
        refresh(w, now);
        return x + 1 > minX && x < maxX && z + 1 > minZ && z < maxZ;
    }

    /**
     * The border is still (not resized in the last 3 s) and the position lies inside it: the client counts the player
     * inside, so blocks outside the border are stone to it. A player can only get outside by a teleport or a shrinking
     * border; the caller treats those cases as unknown.
     */
    boolean walled(World w, double x, double z, long now) {
        refresh(w, now);
        return !Stamps.within(changedNanos, now, MOVING_NANOS) && x > minX && x < maxX && z > minZ && z < maxZ;
    }
}
