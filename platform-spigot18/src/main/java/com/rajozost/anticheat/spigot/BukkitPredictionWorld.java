package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.bukkit.Location;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.World;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;

/**
 * The server's blocks for PredictionA, main thread only: {@code id << 4 | data}, or {@link #UNKNOWN} where the chunk is
 * not loaded or the client may not hold the server's state ({@link BlockSync}, a recent block event). A predicted
 * tick reads a few hundred cells, mostly the same ones for every input tried: each cell is looked up once per client
 * tick in a window around the player ({@link #WINDOW}), without allocating, and only blocks whose shape depends on
 * their data cost a {@code getBlockAt}.
 */
final class BukkitPredictionWorld implements PredictionWorld {

    /** Window half-size around the player (cells): the moves of one tick reach at most about two blocks. */
    private static final int WINDOW = 4;
    private static final int SIDE = WINDOW * 2 + 1;
    private static final int HEIGHT = 10;

    private final WallService.RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    private long now;
    private long flightNanos;
    private long flyingNanos;
    private long acked;
    private int ox;
    private int oy;
    private int oz;
    private final int[] cache = new int[SIDE * SIDE * HEIGHT];
    private final int[] stamp = new int[SIDE * SIDE * HEIGHT];
    private int generation;
    private boolean aloneKnown;
    private boolean alone;
    /** Boats and minecarts this far from the player (a tick's move plus their size) may block its move. */
    private static final double ALONE_REACH = 4.0D;

    BukkitPredictionWorld(WallService.RecentChanges recent) {
        this.recent = recent;
    }

    void use(Player player, BlockSync sync, long now, long flightNanos, long flyingNanos) {
        this.player = player;
        this.world = player.getWorld();
        this.sync = sync;
        this.now = now;
        this.flightNanos = flightNanos;
        this.flyingNanos = flyingNanos;
        Location l = player.getLocation();
        ox = floor(l.getX()) - WINDOW;
        oy = floor(l.getY()) - 4;
        oz = floor(l.getZ()) - WINDOW;
        generation++;
        aloneKnown = false;
    }

    @Override
    public void at(long ackedSequence) {
        if (ackedSequence != acked) {
            acked = ackedSequence;
            generation++;
        }
    }

    @Override
    public boolean mayFly() {
        return player.getAllowFlight() || player.isFlying() || player.isInsideVehicle() || player.isSleeping()
                || (flightNanos != Long.MIN_VALUE && now - flightNanos < BukkitMotionView.FLIGHT_GRACE_NANOS);
    }

    @Override
    public boolean flying() {
        return player.isFlying() || player.isInsideVehicle() || player.isSleeping()
                || (flyingNanos != Long.MIN_VALUE && now - flyingNanos < BukkitMotionView.FLIGHT_GRACE_NANOS);
    }

    /**
     * Answered once per drain for the area around the player's server position (the ticks drained are at most a few
     * blocks from it): one entity scan per player and server tick, not per client tick.
     */
    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (aloneKnown) {
            return alone;
        }
        aloneKnown = true;
        alone = true;
        for (Entity e : player.getNearbyEntities(ALONE_REACH, ALONE_REACH, ALONE_REACH)) {
            // Only boats and minecarts have collision boxes the 1.8.9 client collides with (getCollisionBox); players
            // and mobs never push the client's own player (collideWithNearbyEntities runs only on the server).
            if (e instanceof Boat || e instanceof Minecart) {
                alone = false;
                break;
            }
        }
        return alone;
    }

    @Override
    public int depthStrider() {
        ItemStack boots = player.getInventory().getBoots();
        return boots == null ? 0 : Math.min(3, boots.getEnchantmentLevel(Enchantment.DEPTH_STRIDER));
    }

    @Override
    public int state(int x, int y, int z) {
        int cx = x - ox;
        int cy = y - oy;
        int cz = z - oz;
        if (cx < 0 || cy < 0 || cz < 0 || cx >= SIDE || cy >= HEIGHT || cz >= SIDE) {
            return read(x, y, z);
        }
        int i = (cy * SIDE + cz) * SIDE + cx;
        if (stamp[i] != generation) {
            cache[i] = read(x, y, z);
            stamp[i] = generation;
        }
        return cache[i];
    }

    @SuppressWarnings("deprecation") // 1.8 sends id << 4 | data; Bukkit 1.8 still names blocks by both
    private int read(int x, int y, int z) {
        if (y < 0) {
            return UNKNOWN;
        }
        if (y > 255) {
            return 0;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return UNKNOWN;
        }
        if (!sync.stable(x, y, z, acked, now) || recent.changed(world, x, y, z, now)) {
            return UNKNOWN;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        if (BlockShapes.dataMatters(id)) {
            return id << 4 | (world.getBlockAt(x, y, z).getData() & 0xF);
        }
        return id << 4;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
