package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.util.BoxSet;
import com.rajozost.anticheat.core.version.SwimPose;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Set;

/**
 * The movement checks' view of one player's surroundings (Velocity, KeepSprint, NoSlow, Speed, Fly), main thread only. A box
 * is clear only if every block in it is a type with no 1.8.9 collision box that does not change movement, the client
 * had settled on it ({@link BlockSync}), no block event touched it recently, and the player cannot fly and has not
 * been allowed to for {@link #FLIGHT_GRACE_NANOS}.
 */
final class BukkitMotionView implements MotionView, SwimPose.Cells {

    /**
     * No collision box in any state and no effect on movement. Left out on purpose: liquids, cobweb, ladders and vines
     * (they change motion), snow layers and carpets (thin collision boxes), and anything else.
     */
    private static final Set<Material> PASSABLE = EnumSet.of(
            Material.AIR, Material.LONG_GRASS, Material.DEAD_BUSH, Material.YELLOW_FLOWER, Material.RED_ROSE,
            Material.BROWN_MUSHROOM, Material.RED_MUSHROOM, Material.SAPLING, Material.DOUBLE_PLANT, Material.TORCH,
            Material.REDSTONE_TORCH_ON, Material.REDSTONE_TORCH_OFF, Material.REDSTONE_WIRE, Material.SIGN_POST,
            Material.WALL_SIGN, Material.LEVER, Material.STONE_BUTTON, Material.WOOD_BUTTON, Material.STONE_PLATE,
            Material.WOOD_PLATE, Material.GOLD_PLATE, Material.IRON_PLATE, Material.RAILS, Material.POWERED_RAIL,
            Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL, Material.CROPS, Material.CARROT, Material.POTATO,
            Material.SUGAR_CANE_BLOCK, Material.TRIPWIRE, Material.TRIPWIRE_HOOK, Material.STANDING_BANNER,
            Material.WALL_BANNER, Material.FIRE);

    /** Collision boxes taller than a block (1.5): they reach into the space above the block below the feet. */
    private static final Set<Material> TALL = EnumSet.of(
            Material.FENCE, Material.NETHER_FENCE, Material.SPRUCE_FENCE, Material.BIRCH_FENCE, Material.JUNGLE_FENCE,
            Material.DARK_OAK_FENCE, Material.ACACIA_FENCE, Material.FENCE_GATE, Material.SPRUCE_FENCE_GATE,
            Material.BIRCH_FENCE_GATE, Material.JUNGLE_FENCE_GATE, Material.DARK_OAK_FENCE_GATE,
            Material.ACACIA_FENCE_GATE, Material.COBBLE_WALL);

    /**
     * Blocks that push a player further than its own motion (flowing liquids, moving pistons) or change the motion
     * behind the displacement's back (soul sand multiplies it by 0.4 after the move, cobweb zeroes it).
     */
    private static final Set<Material> PUSHING = EnumSet.of(
            Material.WATER, Material.STATIONARY_WATER, Material.LAVA, Material.STATIONARY_LAVA,
            Material.PISTON_MOVING_PIECE, Material.PISTON_EXTENSION, Material.SOUL_SAND, Material.WEB);

    private static final Set<Material> WATER = EnumSet.of(Material.WATER, Material.STATIONARY_WATER);

    /** Collision boxes that start at the bottom of their cell: a player whose feet are in it stands on them. */
    private static final Set<Material> COVERS = EnumSet.of(Material.CARPET, Material.SNOW);

    /** An entity this close to the box (0.2 reach plus up to a wide mob's half width) may push the player. */
    private static final double ENTITY_REACH = 0.2D + 1.0D;

    /** Blocks whose slipperiness is not the default 0.6 (Block.slipperiness): ice and packed ice 0.98, slime 0.8. */
    private static final Set<Material> SLIPPERY = EnumSet.of(Material.ICE, Material.PACKED_ICE, Material.SLIME_BLOCK);

    /** {@code EntityPlayerSP.pushOutOfBlocks} tests points {@code width * 0.35} from the centre. */
    private static final double PUSH_INSET = 0.6D * 0.35D;

    /** Larger boxes are never judged (a velocity this large is not knockback). */
    private static final int MAX_BLOCKS = 512;
    /**
     * After the server stops allowing flight the client keeps flying until it has processed the abilities packet,
     * and then falls from wherever it was: judged again once that is certainly over.
     */
    static final long FLIGHT_GRACE_NANOS = 5_000_000_000L;

    private final WallService.RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    private long now;
    private long flightNanos;

    BukkitMotionView(WallService.RecentChanges recent) {
        this.recent = recent;
    }

    void use(Player player, BlockSync sync, long now, long flightNanos) {
        pushKnown = false;
        this.player = player;
        this.world = player.getWorld();
        this.sync = sync;
        this.now = now;
        this.flightNanos = flightNanos;
    }

    private boolean mayFly() {
        return player.getAllowFlight() || player.isFlying() || player.isInsideVehicle() || player.isSleeping()
                || (flightNanos != Long.MIN_VALUE && now - flightNanos < FLIGHT_GRACE_NANOS);
    }

    @Override
    public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                         long ackedSequence) {
        if (mayFly()) {
            return false;
        }
        int x0 = floor(minX);
        int y0 = floor(minY);
        int z0 = floor(minZ);
        int x1 = floor(maxX);
        int y1 = floor(maxY);
        int z1 = floor(maxZ);
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 2) * (z1 - z0 + 1) > MAX_BLOCKS || y0 < 1 || y1 > 255) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!loaded(x, z)) {
                    return false;
                }
                if (TALL.contains(type(x, y0 - 1, z))
                        || !settled(x, y0 - 1, z, ackedSequence)) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (!PASSABLE.contains(type(x, y, z)) || !settled(x, y, z, ackedSequence)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public boolean calm(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                        long ackedSequence) {
        if (mayFly()) {
            return false;
        }
        int x0 = floor(minX);
        int y0 = floor(minY);
        int z0 = floor(minZ);
        int x1 = floor(maxX);
        int y1 = floor(maxY);
        int z1 = floor(maxZ);
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_BLOCKS || y0 < 0 || y1 > 255) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!loaded(x, z)) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    // Any other block, settled or not, can only stop or slow the move.
                    if (PUSHING.contains(type(x, y, z))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public boolean stuck(double x, double y, double z, long ackedSequence) {
        int by = floor(y + 0.5D);
        if (by < 0 || by > 254) {
            return true;
        }
        for (int i = 0; i < 4; i++) {
            int bx = floor(x + ((i & 1) == 0 ? -PUSH_INSET : PUSH_INSET));
            int bz = floor(z + ((i & 2) == 0 ? -PUSH_INSET : PUSH_INSET));
            if (!loaded(bx, bz)) {
                return true;
            }
            for (int dy = 0; dy <= 1; dy++) {
                // Vanilla pushes only out of normal cubes; any solid block is taken, an extra skip costs nothing.
                if (type(bx, by + dy, bz).isSolid() || !settled(bx, by + dy, bz,
                        ackedSequence)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double hx = (maxX - minX) / 2.0D + ENTITY_REACH;
        double hy = (maxY - minY) / 2.0D + ENTITY_REACH;
        double hz = (maxZ - minZ) / 2.0D + ENTITY_REACH;
        if (hx > 16.0D || hy > 16.0D || hz > 16.0D) {
            return false;
        }
        Location centre = new Location(world, (minX + maxX) / 2.0D, (minY + maxY) / 2.0D, (minZ + maxZ) / 2.0D);
        for (Entity e : EntityScans.near(world, centre, hx, hy, hz)) {
            // Only boats and minecarts have collision boxes the 1.8.9 client collides with (getCollisionBox); players
            // and mobs never push the client's own player (collideWithNearbyEntities runs only on the server).
            if (e instanceof Boat || e instanceof Minecart) {
                return false;
            }
        }
        return true;
    }

    /** Players and mobs near the player, read once per {@link #use} ({@link #unpushed}). */
    private final BoxSet pushers = new BoxSet();
    private boolean pushKnown;
    private final Location here = new Location(null, 0, 0, 0);

    /** As PredictionA's world ({@link BukkitPredictionWorld#scanPushers}): only asked for 1.9+ clients. */
    @Override
    public boolean unpushed(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!pushKnown) {
            pushKnown = true;
            BukkitPredictionWorld.scanPushers(player, here, pushers);
        }
        return !pushers.overlaps(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public boolean plainFloor(double x, double y, double z, long ackedSequence) {
        int bx = floor(x);
        int by = floor(y) - 1;
        int bz = floor(z);
        if (by < 0 || by > 255 || !loaded(bx, bz)) {
            return false;
        }
        return !SLIPPERY.contains(type(bx, by, bz)) && settled(bx, by, bz, ackedSequence);
    }

    /**
     * Every column under the box's corners (plus the move threshold) at {@code floor(y) - 1} and at the 1.15+
     * {@code floor(y - 0.5000001)} is neither slippery nor a bed (1.12+ bounces), and settled.
     */
    @Override
    public boolean plainFloorUnder(double x, double y, double z, long ackedSequence) {
        int y0 = floor(y - 0.5000001D);
        int y1 = floor(y) - 1;
        if (Math.min(y0, y1) < 0 || Math.max(y0, y1) > 255) {
            return false;
        }
        double h = 0.3D + 0.03D;
        int x0 = floor(x - h);
        int x1 = floor(x + h);
        int z0 = floor(z - h);
        int z1 = floor(z + h);
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (!loaded(bx, bz)) {
                    return false;
                }
                for (int by = Math.min(y0, y1); by <= Math.max(y0, y1); by++) {
                    Material type = type(bx, by, bz);
                    if (SLIPPERY.contains(type) || type == Material.BED_BLOCK || !settled(bx, by, bz, ackedSequence)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** The block at {@code floor(y - 0.5000001)} in every column under the box (as {@link #plainFloorUnder}). */
    @Override
    public boolean soulSandUnder(double x, double y, double z, long ackedSequence) {
        int by = floor(y - 0.5000001D);
        if (by < 0 || by > 255) {
            return false;
        }
        double h = 0.3D + 0.03D;
        int x1 = floor(x + h);
        int z1 = floor(z + h);
        for (int bx = floor(x - h); bx <= x1; bx++) {
            for (int bz = floor(z - h); bz <= z1; bz++) {
                if (!loaded(bx, bz) || type(bx, by, bz) == Material.SOUL_SAND
                        || !settled(bx, by, bz, ackedSequence)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The layer under the feet ({@code floor(feetY - 0.001)}: the block a player standing at {@code feetY} stands in or
     * on) holds a full cube ({@link BukkitBlockView#fullCube}) in every column of the area, settled on the client.
     */
    @Override
    @SuppressWarnings("deprecation") // Bukkit 1.8 still names blocks by id
    public boolean solidFloor(double minX, double minZ, double maxX, double maxZ, double feetY, long ackedSequence) {
        if (mayFly()) {
            return false;
        }
        int x0 = floor(minX);
        int z0 = floor(minZ);
        int x1 = floor(maxX);
        int z1 = floor(maxZ);
        int y = floor(feetY - 0.001D);
        if (y < 0 || y > 255 || (long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_BLOCKS) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!loaded(x, z) || !BukkitBlockView.fullCube(world.getBlockTypeIdAt(x, y, z))
                        || !settled(x, y, z, ackedSequence)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * A block whose collision box can have its top at a height in {@code minFeetY..maxFeetY} lies in the layers from
     * {@code floor(minFeetY) - 1} (full blocks, fences and walls reach 1.5 up) to {@code floor(maxFeetY)} (slabs,
     * carpets, snow). Every block there under the feet must be passable and settled, and no boat or minecart (the only
     * entities a 1.8 player stands on) close.
     */
    @Override
    public boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minFeetY, double maxFeetY,
                               long ackedSequence) {
        if (mayFly()) {
            return false;
        }
        int x0 = floor(minX);
        int z0 = floor(minZ);
        int x1 = floor(maxX);
        int z1 = floor(maxZ);
        int y0 = floor(minFeetY) - 1;
        int y1 = floor(maxFeetY);
        if (y0 < 1 || y1 > 255 || (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_BLOCKS) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!loaded(x, z)) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (!PASSABLE.contains(type(x, y, z)) || !settled(x, y, z, ackedSequence)) {
                        return false;
                    }
                }
            }
        }
        for (Entity e : EntityScans.near(player, 2.0D, 3.0D, 2.0D)) {
            if (e instanceof Boat || e instanceof Minecart) {
                return false;
            }
        }
        return true;
    }

    /** {@link SwimPose} on the blocks around the attack's position. */
    @Override
    public boolean upright(double x, double y, double z, long ackedSequence) {
        poseAcked = ackedSequence;
        return !SwimPose.possible(x, y, z, this);
    }

    /** {@link SwimPose#lowest} on the blocks around the click's position. */
    @Override
    public int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence) {
        poseAcked = ackedSequence;
        return SwimPose.lowest(x, y, z, maySwim, slack, this);
    }

    /** The acknowledged sequence the blocks of {@link #upright} and {@link #lowestPose} must be settled at. */
    private long poseAcked;

    @Override
    public int at(int x, int y, int z) {
        if (!loaded(x, z) || !settled(x, y, z, poseAcked)) {
            return SwimPose.UNSURE;
        }
        Material block = type(x, y, z);
        if (WATER.contains(block)) {
            return SwimPose.WATER;
        }
        return PASSABLE.contains(block) || COVERS.contains(block) ? SwimPose.OPEN : SwimPose.SOLID;
    }

    /**
     * The column's chunk is loaded and it lies inside the world border (outside it the 1.8.9 client collides with
     * stone, which these open-air tests do not model: not clear).
     */
    private boolean loaded(int x, int z) {
        return world.isChunkLoaded(x >> 4, z >> 4) && border.inside(world, x, z, now);
    }

    private final BorderCells border = new BorderCells();

    /**
     * The block type without a {@code CraftBlock} per lookup ({@code getBlockAt} allocates one; these scans read
     * dozens of blocks per player per tick). The caller has checked that the chunk is loaded.
     */
    @SuppressWarnings("deprecation") // Bukkit 1.8 still names blocks by id
    private Material type(int x, int y, int z) {
        return Material.getMaterial(world.getBlockTypeIdAt(x, y, z));
    }

    private boolean settled(int x, int y, int z, long ackedSequence) {
        return sync.stable(x, y, z, ackedSequence, now) && !recent.changed(world, x, y, z, now);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
