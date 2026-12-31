package com.rajozost.anticheat.core.movement.vehicle;

/**
 * One tick of a vehicle its rider moves ({@code docs/CLIENT-VEHICLES.md}), on a modern server: what the client may do
 * from the motion the last tick left. Read in Mojang's code of 1.16.5 to 26.4.1, which share these numbers:
 * {@code AbstractBoat.floatBoat/controlBoat} and {@code LivingEntity.travel} with a player steering.
 *
 * <p>A tick's displacement is the motion it moved with, unless something stopped it, and then the motion on that axis is
 * gone ({@code Entity.move}). So the last displacement never is less than the motion the next tick starts from.
 * Pure functions, no state.
 */
public final class VehiclePhysics {

    /** {@code AbstractBoat.floatBoat}: what is left of the motion in air and on water. */
    public static final double BOAT_AIR = 0.9F;
    /** {@code controlBoat}: forward, turning on the spot, back; forward and back at once is their sum. */
    private static final double BOAT_FORWARD = 0.04F;
    private static final double BOAT_TURN = 0.005F;
    /** {@code floatBoat}: 0.04 / 0.65 for each boat's height it lies in the water, less its weight. */
    private static final double BOAT_LIFT = 1.0D / 0.5625D * 0.04D / 0.65D - 0.04D;
    private static final double[] BOAT_KEYS = {0.0D, BOAT_FORWARD, BOAT_TURN, -BOAT_TURN, BOAT_FORWARD - BOAT_TURN};

    /**
     * {@code LivingEntity.aiStep} up to 1.21.4: a client's mount loses this much more at the start of its tick, as every
     * mob does there. From 1.21.5 on it asks who moves the mob, and a steered mount keeps its motion.
     */
    private static final double CLIENT_DRAG = 0.98D;
    private static final double AIR_DRAG = 0.91F;
    private static final double FALL_DRAG = 0.98F;
    /** {@code LivingEntity.getFrictionInfluencedSpeed}: the ground's share of the speed is this over friction³. */
    private static final double GROUND_SPEED = 0.21600002F;
    /** {@code getFlyingSpeed} with a player steering. */
    public static final double AIR_SPEED = 0.1F;
    /** {@code travelInFluid}: the least drag (Dolphin's Grace) and the least push. */
    private static final double FLUID_DRAG = 0.96F;
    private static final double FLUID_PUSH = 0.02F;
    /** {@code Entity.updateFluidHeightAndDoFluidPushing}: a current's push each tick, before drag and keys. */
    private static final double CURRENT = 0.014D;
    /** {@code AbstractHorse.executeRidersJump}: the forward push of a full jump. */
    public static final double JUMP_PUSH = 0.4F;
    /** {@code Camel.getRiddenSpeed}: what its rider's sprint adds, and {@code executeRidersJump}: a full dash, of its speed. */
    public static final double CAMEL_SPRINT = 0.1F;
    public static final double CAMEL_DASH = 22.2222F;
    /** What a dash lifts it, of a jump. */
    public static final double CAMEL_LIFT = 1.4285F;
    /** {@code aiStep}: a motion below this stops. */
    private static final double CUTOFF = 0.003D;
    /** Slipperiness of blocks without one of their own, and the highest there is (blue ice). */
    public static final double PLAIN_SLIP = 0.6F;
    public static final double MAX_SLIP = 0.989F;
    /** {@code Strider.tick}, {@code getRiddenSpeed}: a strider outside lava, of its speed in it. */
    public static final double COLD = (1.0D - 0.34F) * 0.35F / 0.55F;
    /** {@code Strider}: what its rider gets of its {@code movement_speed}. */
    public static final double STRIDER = 0.55F;

    private VehiclePhysics() {
    }

    /** A boat's free fall from the last tick's {@code y}, or from one the server has just set. */
    public static double boatFall(double y, double gravity) {
        return y - gravity;
    }

    /**
     * The most a boat at or in water rises from an upward motion {@code y}: the water lifts it by how deep it lies, at most
     * a block, and takes a quarter of the motion ({@code floatBoat}); above it the boat only falls. Under {@code flowing}
     * water it keeps its motion.
     */
    public static double boatRise(double y, double gravity, boolean flowing) {
        return Math.max(flowing ? y : y - gravity, (y + BOAT_LIFT) * 0.75D);
    }

    /**
     * How far water may lift a boat that comes into it from the air, falling {@code y}: at once to the surface it finds
     * that far above ({@code getWaterLevelAbove}).
     */
    public static double boatLift(double y) {
        return 2.101D + Math.max(0.0D, -y);
    }

    /**
     * A mount's free fall after a tick that moved it {@code y}.
     *
     * @param raw     the server has just set {@code y}, which has had no gravity and drag yet
     * @param dragged the client takes {@link #CLIENT_DRAG}
     */
    public static double mountFall(double y, double gravity, boolean raw, boolean dragged) {
        double moved = raw ? y : (y - gravity) * FALL_DRAG;
        return cut(dragged ? moved * CLIENT_DRAG : moved);
    }

    /**
     * How far {@code (dx, dz)} is from any move a boat in free air makes from the motion {@code (mx, mz)}, looking
     * {@code yaw}: every key gives one exact push along the look.
     */
    public static double boatMiss(double mx, double mz, double dx, double dz, float yaw) {
        double rad = yaw * (Math.PI / 180.0D);
        double sin = -Math.sin(rad);
        double cos = Math.cos(rad);
        double rx = dx - mx * BOAT_AIR;
        double rz = dz - mz * BOAT_AIR;
        double best = Double.MAX_VALUE;
        for (double push : BOAT_KEYS) {
            double ex = rx - sin * push;
            double ez = rz - cos * push;
            best = Math.min(best, ex * ex + ez * ez);
        }
        return Math.sqrt(best);
    }

    /**
     * How much farther {@code (dx, dz)} is than a steered mount in free air gets from {@code (mx, mz)}: its push is
     * {@code speed / 10} in any direction. {@code raw}: the server has just set the motion (no drag yet);
     * {@code dragged}: the client takes {@link #CLIENT_DRAG}.
     */
    public static double mountMiss(double mx, double mz, double dx, double dz, double speed, boolean raw,
                                   boolean dragged) {
        double drag = (raw ? 1.0D : AIR_DRAG) * (dragged ? CLIENT_DRAG : 1.0D);
        return away(mx * drag, mz * drag, dx, dz) - speed * AIR_SPEED;
    }

    /**
     * The longest horizontal move from the motion {@code last} (its length), whatever way it steers.
     *
     * @param solid a block may be under it, the slipperiest {@code slip} (only a boat keeps more on a slippery one);
     *              {@code fluid} water or lava may be there, {@code water} water
     * @param raw   no drag is taken: a mount's motion the server has just set, a boat's as it comes into water
     * @param stood it certainly stood on a block when the drag was taken: {@code slip} is the least there is of it
     * @param dragged the client takes {@link #CLIENT_DRAG}
     */
    public static double reach(boolean boat, double last, double speed, boolean solid, double slip, boolean fluid,
                               boolean water, boolean raw, boolean stood, boolean dragged) {
        double current = fluid ? CURRENT : 0.0D;
        if (boat) {
            // The current, the drag and the push are applied to every motion alike, before the move.
            return (last + current) * (raw ? 1.0D : stood ? slip : solid ? Math.max(BOAT_AIR, slip) : BOAT_AIR)
                    + BOAT_FORWARD;
        }
        // The drag is of what it stood on the tick before, the push of what it stands on now.
        double drag = stood ? slip * AIR_DRAG : AIR_DRAG;
        double push = speed * AIR_SPEED;
        if (solid || fluid) {
            // A strider stands on lava. Slipperier ground pushes less.
            push = Math.max(push, speed * (GROUND_SPEED / (PLAIN_SLIP * PLAIN_SLIP * PLAIN_SLIP)));
        }
        if (water) {
            drag = FLUID_DRAG;
            push = Math.max(push, FLUID_PUSH);
        }
        // It took its drag at the end of the last tick, before the current of this one.
        return (last * (raw ? 1.0D : drag) + current) * (dragged ? CLIENT_DRAG : 1.0D) + push;
    }

    private static double away(double mx, double mz, double dx, double dz) {
        double ex = dx - cut(mx);
        double ez = dz - cut(mz);
        return Math.sqrt(ex * ex + ez * ez);
    }

    private static double cut(double v) {
        return Math.abs(v) < CUTOFF ? 0.0D : v;
    }
}
