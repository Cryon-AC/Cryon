package com.rajozost.anticheat.core.sight;

/**
 * Where a walking player's eye can be some ticks from now: a box around every point it can reach, cut at walls of full
 * blocks. For hiding what the player cannot see ({@link SightLine}): the server knows where the player was one trip ago,
 * and what it sends now arrives one trip later.
 *
 * <p>Each axis is bounded alone from vanilla's friction and acceleration, on the ground and in the air, whichever takes
 * it further. Too large a box only costs a hidden player; too small a one shows somebody late. A player who flies,
 * rides, swims, glides or was just pushed or teleported moves by other rules: the caller hides nobody from it.
 *
 * <p>Reused, for one thread; allocates nothing after the first call.
 */
public final class EyeReach {

    /** Friction on normal ground (0.6 * 0.91) and in the air. */
    private static final double GROUND = 0.546D;
    private static final double AIR = 0.91D;
    /** Acceleration in the air while sprinting. */
    private static final double AIR_ACCELERATION = 0.026D;
    /** What a jump while sprinting adds along the look. */
    private static final double JUMP_BOOST = 0.2D;
    private static final double JUMP = 0.42D;
    private static final double GRAVITY = 0.08D;
    private static final double DRAG = 0.98D;
    /** Half the player's width: an eye is never closer to a wall. */
    private static final double HALF_WIDTH = 0.3D;
    /** The eye stops this far under a ceiling at least (1.8 - 1.62, less for a sneaking player). */
    private static final double HEAD = 0.1D;
    /** More blocks than this on one layer are not looked at: the box is not cut there. */
    private static final int MAX_CELLS = 256;

    /** {@code minX, minY, minZ, maxX, maxY, maxZ}. */
    private final double[] box = new double[6];
    private final double[] start = new double[6];

    /** How the player moved lately, as its packets tell. */
    public static final class Motion {
        public double x;
        /** The feet. */
        public double y;
        public double z;
        /** Slowest and fastest it may have moved in its last tick: the server does not know which packets were one tick. */
        public double minVx;
        public double maxVx;
        public double minVz;
        public double maxVz;
        public double vy;
        /** Lowest and highest eye above the feet the player can have (sneaking or not). */
        public double lowEye;
        public double highEye;
        /** Acceleration on the ground in a tick: 0.13 for a sprinting player without effects. */
        public double acceleration;
        /** What the Jump Boost effect adds to a jump: 0.1 per level. */
        public double jumpBoost;
    }

    /** The box after up to {@code ticks} ticks. The array is this object's own and changes with the next call. */
    public double[] after(Motion m, int ticks, BlockView opaque) {
        start[0] = m.x;
        start[1] = m.y + m.lowEye;
        start[2] = m.z;
        start[3] = m.x;
        start[4] = m.y + m.highEye;
        start[5] = m.z;
        box[0] = m.x - along(-m.minVx, m.acceleration, ticks);
        box[1] = start[1] - down(m.vy, ticks);
        box[2] = m.z - along(-m.minVz, m.acceleration, ticks);
        box[3] = m.x + along(m.maxVx, m.acceleration, ticks);
        box[4] = start[4] + up(m, ticks);
        box[5] = m.z + along(m.maxVz, m.acceleration, ticks);
        // Twice: a side that was cut leaves the others smaller layers to be full.
        for (int pass = 0; pass < 2; pass++) {
            for (int axis = 0; axis < 3; axis++) {
                cut(axis, opaque);
            }
        }
        return box;
    }

    /** Furthest along one direction, {@code v} being the speed that way. */
    private static double along(double v, double acceleration, int ticks) {
        double sum = 0.0D;
        double speed = v;
        for (int i = 0; i < ticks; i++) {
            // One sprint jump fits in the ticks looked ahead; it leaves in the first of them at the earliest.
            double boost = i == 0 ? JUMP_BOOST : 0.0D;
            speed = Math.max(speed * AIR + AIR_ACCELERATION, speed * GROUND + acceleration) + boost;
            sum += Math.max(0.0D, speed);
        }
        return sum;
    }

    /** Highest a jump in any of the ticks, or the way up it is on already, brings the player. */
    private static double up(Motion m, int ticks) {
        double jump = 0.0D;
        double speed = Math.max(JUMP + m.jumpBoost, m.vy);
        for (int i = 0; i < ticks && speed > 0.0D; i++) {
            jump += speed;
            speed = (speed - GRAVITY) * DRAG;
        }
        return jump;
    }

    private static double down(double vy, int ticks) {
        double sum = 0.0D;
        double speed = Math.min(0.0D, vy);
        for (int i = 0; i < ticks; i++) {
            speed = (speed - GRAVITY) * DRAG;
            sum -= speed;
        }
        return sum;
    }

    /** Ends the box at the first layer that is full wherever the box may cross it, on both sides of the start. */
    private void cut(int axis, BlockView opaque) {
        double gap = axis == 1 ? HEAD : HALF_WIDTH;
        int first = floor(start[axis + 3]);
        int last = floor(box[axis + 3] + gap);
        for (int layer = first; layer <= last; layer++) {
            if (full(axis, layer, opaque)) {
                box[axis + 3] = Math.max(start[axis + 3], Math.min(box[axis + 3], layer - gap));
                break;
            }
        }
        // Feet stand on a floor: the eye stays its own height above it.
        double below = axis == 1 ? 0.0D : HALF_WIDTH;
        first = floor(start[axis]);
        last = floor(box[axis] - below);
        for (int layer = first; layer >= last; layer--) {
            if (full(axis, layer, opaque)) {
                box[axis] = Math.min(start[axis], Math.max(box[axis], layer + 1.0D + below));
                break;
            }
        }
    }

    private boolean full(int axis, int layer, BlockView opaque) {
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        return SightLine.covered(axis, layer, box[b], box[b + 3], box[c], box[c + 3], MAX_CELLS, opaque);
    }

    private static int floor(double d) {
        return (int) Math.floor(d);
    }
}
