package com.rajozost.anticheat.live;

import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;

/**
 * A {@link ModernWalker} in a fight ({@link ModernClient#fight}): it runs at the other player and hits it when its
 * crosshair is on it, with no block before ({@code GameRenderer.pick}), or also through what is between. A click of the
 * fight is the tick's only one.
 */
public final class ModernFighter extends ModernWalker {

    /** {@code BLOCK_INTERACTION_RANGE}. */
    private static final double BLOCKS = 4.5D;
    /** It runs at the other player from farther away than this. */
    private static final double NEAR = 1.5D;
    /** Ticks without a hit after which it looks for a way around whatever is between them, for a second at a time. */
    private static final int LOST = 60;
    private static final int AROUND = 20;

    private final boolean through;
    /** Digs and builds as it fights; the blocks may part the two for a minute. */
    private final boolean builds;
    private final Random random;
    /** Ticks since its last hit. */
    private int since;
    private double[] other;
    private boolean clicked;
    private volatile int open;
    private volatile int behind;
    private volatile int cubes;
    /** Before its first fight it stands where it is. */
    private volatile boolean still = true;
    /** Between two fights it walks about, as players do. */
    private volatile boolean resting;

    public ModernFighter(float speed, long seed, boolean through, boolean builds) {
        super(speed, seed, Cheat.NONE);
        this.through = through;
        this.builds = builds;
        random = new Random(seed + 2000L);
    }

    /** Hits with nothing between. */
    public int open() {
        return open;
    }

    /** Hits on a player behind a block: those of the cheat, or those it did not make. */
    public int behind() {
        return behind;
    }

    /** Those of {@link #behind} that go through a whole block, which hides more than its outline's edge. */
    public int cubes() {
        return cubes;
    }

    @Override
    public void on(boolean on) {
        super.on(on && builds);
        still &= !on;
        resting = !on;
    }

    @Override
    public float yaw(int tick, float now) {
        return now;
    }

    @Override
    public void sees(double x, double y, double z) {
        other = new double[] {x, y, z};
        clicked = false;
    }

    @Override
    public boolean hits(double x, double y, double z, Vec3 look, double distance, double reach) {
        clicked = true;
        if (!(distance <= reach)) {
            return false;
        }
        if (distance > 0.0D && world.clip(x, y, z, look, Math.max(BLOCKS, reach)) <= distance) {
            behind++;
            if (world.clip(x, y, z, look, distance, true) < distance) {
                cubes++;
            }
            return through;
        }
        open++;
        since = 0;
        return true;
    }

    @Override
    boolean busy() {
        return clicked;
    }

    @Override
    public ModernClient.Move move(int tick) {
        if (still) {
            mover.updatePose(mover.sneak);
            return new ModernClient.Move(mover.x, mover.y, mover.z, mover.onGround, false);
        }
        if (resting) {
            return super.move(tick);
        }
        since++;
        boolean around = since >= LOST && since % LOST < AROUND;
        if (around && since % LOST == 0) {
            mover.yaw = random.nextInt(360);
        } else if (!around && other != null && random.nextInt(4) > 0) {
            double dx = other[0] - mover.x;
            double dz = other[2] - mover.z;
            if (Math.hypot(dx, dz) > NEAR) {
                mover.yaw = (float) Math.toDegrees(Math.atan2(dx, dz));
            }
        }
        return super.move(tick);
    }
}
