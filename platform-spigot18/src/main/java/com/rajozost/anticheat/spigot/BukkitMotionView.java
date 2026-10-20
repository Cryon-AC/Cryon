package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Set;

/**
 * The Velocity checks' view of one player's surroundings, main thread only. A box is clear only if every block in it
 * is a type with no 1.8.9 collision box that does not change movement, the client had settled on it
 * ({@link BlockSync}), no block event touched it recently, and the player cannot fly.
 */
final class BukkitMotionView implements MotionView {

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

    /** Larger boxes are never judged (a velocity this large is not knockback). */
    private static final int MAX_BLOCKS = 512;

    private final WallService.RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    private long now;

    BukkitMotionView(WallService.RecentChanges recent) {
        this.recent = recent;
    }

    void use(Player player, BlockSync sync, long now) {
        this.player = player;
        this.world = player.getWorld();
        this.sync = sync;
        this.now = now;
    }

    @Override
    public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                         long ackedSequence) {
        if (player.getAllowFlight() || player.isFlying() || player.isInsideVehicle()) {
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
                if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                    return false;
                }
                if (TALL.contains(world.getBlockAt(x, y0 - 1, z).getType())
                        || !settled(x, y0 - 1, z, ackedSequence)) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (!PASSABLE.contains(world.getBlockAt(x, y, z).getType()) || !settled(x, y, z, ackedSequence)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean settled(int x, int y, int z, long ackedSequence) {
        return sync.stable(x, y, z, ackedSequence, now) && !recent.changed(world, x, y, z, now);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
