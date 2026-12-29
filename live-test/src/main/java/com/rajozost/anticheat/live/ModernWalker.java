package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.sim.ModernMover;

import java.util.Random;

/**
 * A {@link ModernBuilder} on its feet: it runs into the blocks that it sees, jumps, falls and is knocked away
 * ({@link ModernMover}), and clicks the ones near it. Where the server refuses a dig it had walked into, its client puts
 * it back ({@code ClientLevel.syncBlockState}).
 */
public class ModernWalker extends ModernBuilder implements ModernWorld.Body {

    /** What it does now and then in spite of the blocks. */
    public enum Cheat {
        NONE,
        /** Walks on where a block stopped it. */
        WALLS,
        /** Falls into or through the block it stands on. */
        FLOORS
    }

    /** Ticks between two of its cheats: enough of them in 40 seconds that a few unlucky ones do not decide the run. */
    private static final int CHEAT_TICKS = 40;
    /** {@code BLOCK_INTERACTION_RANGE}, to the middle of the block. */
    private static final double REACH = 4.0D;
    private static final double EYE = 1.62D;

    final ModernMover mover = new ModernMover(world::boxes);
    private final Random random;
    private final Cheat cheat;
    private int lastCheat;
    private volatile int cheated;
    private volatile int walked;
    private volatile int wentBack;

    public ModernWalker(float speed, long seed, Cheat cheat) {
        super(false, speed, seed);
        random = new Random(seed + 1000L);
        this.cheat = cheat;
        world.body(this);
    }

    /** Ticks in which it moved. */
    public int walked() {
        return walked;
    }

    public int cheated() {
        return cheated;
    }

    /** How often its client put it back. */
    public int wentBack() {
        return wentBack;
    }

    @Override
    public void placed(double x, double y, double z) {
        world.log((int) Math.floor(x), (int) Math.floor(z), "put at " + x + " " + y + " " + z);
        mover.place(x, y, z);
    }

    @Override
    public double eye() {
        return mover.eyeY() - mover.y;
    }

    @Override
    public boolean sneaks() {
        return mover.sneak;
    }

    @Override
    public void told(int pose) {
        mover.told(pose == ModernPlayer.CROUCHING ? 1 : pose == ModernPlayer.SWIMMING ? 2 : 0);
    }

    @Override
    public ModernClient.Move move(int tick) {
        double x = mover.x;
        double z = mover.z;
        underWater = world.underWater(x, mover.eyeY(), z);
        mover.wander(random);
        if (cheat != Cheat.NONE && tick - lastCheat >= CHEAT_TICKS && cheats()) {
            lastCheat = tick;
            cheated++;
            world.log((int) Math.floor(mover.x), (int) Math.floor(mover.z),
                    "cheats to " + mover.x + " " + mover.y + " " + mover.z);
        }
        if (mover.x != x || mover.z != z) {
            walked++;
        }
        return new ModernClient.Move(mover.x, mover.y, mover.z, mover.onGround, mover.stopped());
    }

    private boolean cheats() {
        if (cheat == Cheat.WALLS) {
            return mover.clip(0.3D + random.nextDouble());
        }
        if (!mover.onGround) {
            return false;
        }
        mover.y -= 1 + random.nextInt(2);
        return true;
    }

    /** Mostly a block in its way. */
    @Override
    int[] aims() {
        int x = (int) Math.floor(mover.x + (random.nextInt(3) - 1) * 0.6D);
        int y = (int) Math.floor(mover.y) + random.nextInt(2);
        int z = (int) Math.floor(mover.z + (random.nextInt(3) - 1) * 0.6D);
        return random.nextInt(4) == 0 || !inRegion(x, y, z) ? super.aims() : new int[] {x, y, z};
    }

    @Override
    boolean reaches(int x, int y, int z) {
        double dx = x + 0.5D - mover.x;
        double dy = y + 0.5D - mover.y - EYE;
        double dz = z + 0.5D - mover.z;
        return dx * dx + dy * dy + dz * dz < REACH * REACH;
    }

    @Override
    boolean grounded() {
        return mover.onGround;
    }

    @Override
    boolean inTheWay(int x, int y, int z, int state) {
        return mover.collides(x, y, z, world.boxes(state));
    }

    @Override
    public double[] feet() {
        return new double[] {mover.x, mover.y, mover.z};
    }

    @Override
    public void restored(int x, int y, int z, double[] feet) {
        if (mover.collides(x, y, z)) {
            wentBack++;
            world.log(x, z, "went back to " + feet[0] + " " + feet[1] + " " + feet[2] + " for " + x + " " + y + " " + z);
            mover.x = feet[0];
            mover.y = feet[1];
            mover.z = feet[2];
        }
    }
}
