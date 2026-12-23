package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Set;

/**
 * The movement checks' view of one player's surroundings (SprintA, swimming poses), main thread only. A box is
 * clear only if every block in it is a type with no 1.8.9 collision box that does not change movement, the client had
 * settled on it ({@link BlockSync}), no block event touched it recently, and the player cannot fly and has not been
 * allowed to for {@link #FLIGHT_GRACE_NANOS}.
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

    private static final Set<Material> WATER = EnumSet.of(Material.WATER, Material.STATIONARY_WATER);

    /** Collision boxes that start at the bottom of their cell: a player whose feet are in it stands on them. */
    private static final Set<Material> COVERS = EnumSet.of(Material.CARPET, Material.SNOW);

    /** Larger boxes are never judged (a velocity this large is not knockback). */
    private static final int MAX_BLOCKS = 512;
    /**
     * After the server stops allowing flight the client keeps flying until it has processed the abilities packet,
     * and then falls from wherever it was: judged again once that is certainly over.
     */
    static final long FLIGHT_GRACE_NANOS = 5_000_000_000L;

    private final RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    private long now;
    private long flightNanos;

    BukkitMotionView(RecentChanges recent) {
        this.recent = recent;
    }

    void use(Player player, BlockSync sync, long now, long flightNanos) {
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
    @SuppressWarnings("deprecation") // Bukkit 1.8 still names blocks by id
    public int at(int x, int y, int z) {
        if (!loaded(x, z) || !settled(x, y, z, poseAcked)) {
            return SwimPose.UNSURE;
        }
        Material block = type(x, y, z);
        if (WATER.contains(block)) {
            return SwimPose.WATER;
        }
        if (PASSABLE.contains(block) || COVERS.contains(block)) {
            return SwimPose.OPEN;
        }
        // Farmland is lower from 1.10 on.
        return BlockShapes.fullCube(world.getBlockTypeIdAt(x, y, z), Protocols.V1_10) ? SwimPose.FULL : SwimPose.SOLID;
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
        return sync.stable(x, y, z, ackedSequence, now) && !recent.changed(world, x, y, z, now)
                && !recent.unsent(x, y, z);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
