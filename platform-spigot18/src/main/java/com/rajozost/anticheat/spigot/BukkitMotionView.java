package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.World;
import org.bukkit.entity.Player;


/**
 * The movement checks' view of one player's surroundings (swimming poses), main thread only. A box is
 * clear only if every block in it is a type with no 1.8.9 collision box that does not change movement, the client had
 * settled on it ({@link BlockSync}), no block event touched it recently, and the player cannot fly and has not been
 * allowed to for {@link #FLIGHT_GRACE_NANOS}.
 */
final class BukkitMotionView implements MotionView, SwimPose.Cells {

    /**
     * No collision box in any state and no effect on movement. Left out on purpose: liquids, cobweb, ladders and vines
     * (they change motion), snow layers and carpets (thin collision boxes), and anything else.
     */
    private static final byte PASSABLE = 1;
    /** Collision boxes taller than a block (1.5): they reach into the space above the block below the feet. */
    private static final byte TALL = 2;
    private static final byte WATER = 3;
    /** Collision boxes that start at the bottom of their cell: a player whose feet are in it stands on them. */
    private static final byte COVERS = 4;
    private static final byte[] KINDS = new byte[256];

    static {
        fill(PASSABLE, 0, 6, 31, 32, 37, 38, 39, 40, 175, // air, sapling, grass, flowers, mushrooms
                27, 28, 66, 157, 50, 75, 76, 55, 69, 77, 143, // rails, torches, redstone wire, lever, buttons
                70, 72, 147, 148, 63, 68, 176, 177, // plates, signs, banners
                59, 141, 142, 83, 131, 132, 51); // crops, sugar cane, tripwire, fire
        fill(TALL, 85, 113, 188, 189, 190, 191, 192, 107, 183, 184, 185, 186, 187, 139); // fences, gates, cobblestone wall
        fill(WATER, 8, 9);
        fill(COVERS, 78, 171); // snow, carpet
    }

    private static void fill(byte kind, int... ids) {
        for (int id : ids) {
            KINDS[id] = kind;
        }
    }

    /** Larger boxes are never judged (a velocity this large is not knockback). */
    private static final int MAX_BLOCKS = 512;
    /**
     * After the server stops allowing flight the client keeps flying until it has processed the abilities packet,
     * and then falls from wherever it was: judged again once that is certainly over.
     */
    static final long FLIGHT_GRACE_NANOS = 5_000_000_000L;

    private final NumericBlocks numbers;
    private final RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    private long now;
    private long flightNanos;

    BukkitMotionView(NumericBlocks numbers, RecentChanges recent) {
        this.numbers = numbers;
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
                if (kind(x, y0 - 1, z) == TALL || !settled(x, y0 - 1, z, ackedSequence)) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (kind(x, y, z) != PASSABLE || !settled(x, y, z, ackedSequence)) {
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
    public int at(int x, int y, int z) {
        if (!loaded(x, z) || !settled(x, y, z, poseAcked)) {
            return SwimPose.UNSURE;
        }
        byte kind = kind(x, y, z);
        if (kind == WATER) {
            return SwimPose.WATER;
        }
        if (kind == PASSABLE || kind == COVERS) {
            return SwimPose.OPEN;
        }
        // Farmland is lower from 1.10 on.
        return BlockShapes.fullCube(numbers.id(world, x, y, z), Protocols.V1_10) ? SwimPose.FULL : SwimPose.SOLID;
    }

    /**
     * The column's chunk is loaded and it lies inside the world border (outside it the 1.8.9 client collides with
     * stone, which these open-air tests do not model: not clear).
     */
    private boolean loaded(int x, int z) {
        return world.isChunkLoaded(x >> 4, z >> 4) && border.inside(world, x, z, now);
    }

    private final BorderCells border = new BorderCells();

    /** The caller has checked that the chunk is loaded. */
    private byte kind(int x, int y, int z) {
        int id = numbers.id(world, x, y, z);
        return id < KINDS.length ? KINDS[id] : 0;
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
