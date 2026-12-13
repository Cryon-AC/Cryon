package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockHardness;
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
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * The server's blocks for PredictionA, read while the main thread waits for the drains (one instance per drain lane): {@code id << 4 | data}, or {@link #UNKNOWN} where the chunk is
 * not loaded or the client may not hold the server's state ({@link BlockSync}, a recent block event). A predicted
 * tick reads a few hundred cells, mostly the same ones for every input tried: each cell is looked up once per client
 * tick in a window around the player ({@link #WINDOW}), without allocating, and only blocks whose shape depends on
 * their data cost a {@code getBlockAt}.
 */
final class BukkitPredictionWorld implements PredictionWorld, BlockSync.StartBreaks {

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
    private long acked;
    private long tickNanos;
    private java.util.UUID self;
    /** A cell of this generation was not simply the world's state: it may depend on the tick's time (a dig). */
    private boolean timeDependent;
    /** Haste amplifier now (-1 none), read once per drain when a dug block needs it; {@code Integer.MIN_VALUE} unread. */
    private int haste = Integer.MIN_VALUE;
    /** The highest Haste amplifier the client may still have in this tick ({@link #clientHaste}). */
    private int clientHaste = -1;
    private int ox;
    private int oy;
    private int oz;
    private final int[] cache = new int[SIDE * SIDE * HEIGHT];
    private final int[] stamp = new int[SIDE * SIDE * HEIGHT];
    private int generation;
    private final BorderCells border = new BorderCells();
    /** Blocks outside the world border are stone to this player's client ({@link BorderCells#walled}). */
    private boolean walled;
    /**
     * When each player was last outside the world border: its client may count it outside for a while after. Shared
     * by every drain lane (a player may be drained on any of them).
     */
    private final java.util.Map<java.util.UUID, Long> outsideBorder;
    private static final long OUTSIDE_NANOS = 10_000_000_000L;
    /** Depth Strider of the armor, read once per drain ({@code -1} unread). */
    private int strider = -1;
    private boolean aloneKnown;
    /** Boats and minecarts this far from the player (the moves drained plus their size) may block its move. */
    private static final double ALONE_REACH = 8.0D;
    private static final int MAX_OBSTACLES = 16;
    /**
     * How far the client's copy of a boat or minecart may be from the server's: it interpolates towards each position
     * over 3 ticks (boats 5 more with a rider) and moves it itself meanwhile; plus the entity's speed for the ping.
     */
    private static final double OBSTACLE_MARGIN = 1.0D;
    private static final double OBSTACLE_SPEED_TICKS = 10.0D;
    // Boxes (min x/y/z, max x/y/z) of the boats and minecarts near the player, grown by their margin. Once per drain.
    private final double[] obstacles = new double[MAX_OBSTACLES * 6];
    private int obstacleCount;
    /** More than {@link #MAX_OBSTACLES} near: every box counts as crowded. */
    private boolean obstacleOverflow;

    private final PistonCells pistons;

    BukkitPredictionWorld(WallService.RecentChanges recent, PistonCells pistons,
                          java.util.Map<java.util.UUID, Long> outsideBorder) {
        this.recent = recent;
        this.pistons = pistons;
        this.outsideBorder = outsideBorder;
    }

    void use(Player player, BlockSync sync, long now, long flightNanos) {
        this.player = player;
        this.self = player.getUniqueId();
        this.world = player.getWorld();
        this.sync = sync;
        this.now = now;
        this.flightNanos = flightNanos;
        Location l = player.getLocation();
        walled = border.walled(world, l.getX(), l.getZ(), now);
        if (!walled) {
            outsideBorder.put(self, now);
        } else if (!outsideBorder.isEmpty()) {
            Long out = outsideBorder.get(self);
            if (out != null && now - out < OUTSIDE_NANOS) {
                walled = false;
            } else if (out != null) {
                outsideBorder.remove(self);
            }
        }
        ox = floor(l.getX()) - WINDOW;
        oy = floor(l.getY()) - 4;
        oz = floor(l.getZ()) - WINDOW;
        generation++;
        timeDependent = false;
        haste = Integer.MIN_VALUE;
        aloneKnown = false;
        strider = -1;
    }

    @Override
    public void at(long ackedSequence) {
        at(ackedSequence, tickNanos);
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        if (tickNanos != this.tickNanos) {
            sync.clientTick();
        }
        if (ackedSequence != acked || (timeDependent && tickNanos != this.tickNanos)) {
            acked = ackedSequence;
            generation++;
            timeDependent = false;
        }
        this.tickNanos = tickNanos;
    }

    @Override
    public void clientHaste(int amplifier) {
        if (amplifier != clientHaste) {
            clientHaste = amplifier;
            // Cached cells may hold a dug block's answer for the other level.
            generation++;
        }
    }

    @Override
    public boolean mayFly() {
        return player.getAllowFlight() || player.isFlying() || player.isInsideVehicle() || player.isSleeping()
                || (flightNanos != Long.MIN_VALUE && now - flightNanos < BukkitMotionView.FLIGHT_GRACE_NANOS);
    }

    /**
     * Riding or sleeping only: flight is predicted from the client's own packets (C13, S39; see ClientFlight), so a
     * player who may fly or flies is judged.
     */
    @Override
    public boolean flying() {
        return player.isInsideVehicle() || player.isSleeping();
    }

    /**
     * True if no boat or minecart (the only entities the 1.8.9 client collides with: {@code getCollisionBox}; players
     * and mobs never push the client's own player) may be in the box: their boxes near the player are read once per
     * drain (one entity scan per player and server tick) and grown by how far the client's copy may be.
     */
    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!aloneKnown) {
            aloneKnown = true;
            obstacleCount = 0;
            obstacleOverflow = false;
            for (Entity e : player.getNearbyEntities(ALONE_REACH, ALONE_REACH, ALONE_REACH)) {
                double half;
                double height;
                if (e instanceof Boat) {
                    half = 0.75D;
                    height = 0.6D;
                } else if (e instanceof Minecart) {
                    half = 0.49D;
                    height = 0.7D;
                } else {
                    continue;
                }
                if (obstacleCount == MAX_OBSTACLES) {
                    obstacleOverflow = true;
                    break;
                }
                Location l = e.getLocation();
                org.bukkit.util.Vector v = e.getVelocity();
                double m = OBSTACLE_MARGIN + OBSTACLE_SPEED_TICKS * Math.sqrt(v.getX() * v.getX()
                        + v.getY() * v.getY() + v.getZ() * v.getZ());
                int i = obstacleCount * 6;
                obstacles[i] = l.getX() - half - m;
                obstacles[i + 1] = l.getY() - m;
                obstacles[i + 2] = l.getZ() - half - m;
                obstacles[i + 3] = l.getX() + half + m;
                obstacles[i + 4] = l.getY() + height + m;
                obstacles[i + 5] = l.getZ() + half + m;
                obstacleCount++;
            }
        }
        if (obstacleOverflow) {
            return false;
        }
        for (int k = 0; k < obstacleCount; k++) {
            int i = k * 6;
            if (maxX > obstacles[i] && minX < obstacles[i + 3] && maxY > obstacles[i + 1] && minY < obstacles[i + 4]
                    && maxZ > obstacles[i + 2] && minZ < obstacles[i + 5]) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int depthStrider() {
        if (strider >= 0) {
            return strider;
        }
        // EnchantmentHelper.getDepthStriderModifier: the highest level on any armor piece (EntityPlayer.getInventory
        // is the armor), capped at 3 by moveEntityWithHeading.
        int level = 0;
        for (ItemStack piece : player.getInventory().getArmorContents()) {
            if (piece != null) {
                level = Math.max(level, piece.getEnchantmentLevel(Enchantment.DEPTH_STRIDER));
            }
        }
        strider = Math.min(3, level);
        return strider;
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
        if (!border.inside(world, x, z, now)) {
            // World.getCollidingBoundingBoxes: stone for a player inside the border.
            return walled ? 1 << 4 : UNKNOWN;
        }
        int id = world.getBlockTypeIdAt(x, y, z);
        int state = BlockShapes.dataMatters(id) ? id << 4 | (world.getBlockAt(x, y, z).getData() & 0xF) : id << 4;
        if (recent.changedByOther(world, x, y, z, now, self) && recent.pistonOnly(world, x, y, z)) {
            long piston = pistons.piston(world, x, y, z);
            if (piston != Long.MIN_VALUE) {
                return pistonCell(x, y, z, state, piston);
            }
            // Next to a piston's move but not changed by it: the world's state.
        } else if (recent.changedByOther(world, x, y, z, now, self)) {
            // Another player placed or broke it once: the old state or the new one until the change is answered.
            int prior = recent.prior(world, x, y, z);
            if (prior < 0 || (prior == 0) == (state == 0)) {
                return UNKNOWN;
            }
            int sent = sync.otherChange(x, y, z, state, recent.changedAt(world, x, y, z), acked, now);
            return sent < 0 ? UNKNOWN : sent > 0 ? state : (state == 0 ? prior : state) | OR_AIR;
        }
        // The world's state, air or both while only this player's digging changed it (BlockSync.clientState).
        int client = sync.clientState(x, y, z, state, this, acked, now, tickNanos);
        if (client != state) {
            timeDependent = true;
        }
        return client < 0 ? UNKNOWN : client;
    }

    /**
     * A cell only a piston changed in the window: the state before the move while the client has certainly not
     * handled the piston's {@code S24}, the world's once its TileEntityPiston has certainly placed the blocks (and the
     * server's has too), unknown while it may be moving them (the moving block's box and the pushes depend on the
     * tick it handled it in) or if this client was not sent the move.
     */
    private int pistonCell(int x, int y, int z, int state, long piston) {
        if (piston < 0) {
            return UNKNOWN;
        }
        int phase = sync.pistonPhase(PistonCells.keyX(piston), PistonCells.keyY(piston), PistonCells.keyZ(piston),
                acked);
        if (phase == BlockSync.PISTON_BEFORE) {
            return pistons.before(world, x, y, z);
        }
        if (phase == BlockSync.PISTON_DONE && state >>> 4 != 36 && sync.pistonSettled(x, y, z, state, acked)) {
            return state;
        }
        // Moving: decided again next tick even with the same answered transaction.
        timeDependent = true;
        return UNKNOWN;
    }

    /** {@link BlockHardness#mayBreakAtStart} with the player's Haste (read once per drain, only for a dug block). */
    @Override
    public boolean mayBreakAtStart(int state) {
        int id = state >> 4;
        if (haste == Integer.MIN_VALUE) {
            haste = -1;
            for (PotionEffect e : player.getActivePotionEffects()) {
                if (PotionEffectType.FAST_DIGGING.equals(e.getType())) {
                    haste = Math.max(haste, e.getAmplifier());
                }
            }
        }
        // Haste removed (or lowered) on the server stays on the client until it processes the packet.
        return BlockHardness.mayBreakAtStart(id, Math.max(haste, clientHaste));
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
