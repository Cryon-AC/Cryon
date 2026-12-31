package com.rajozost.anticheat.core.tracking;

/** The last pistons a client was told of: it moves their blocks itself, in ticks of its own. */
public final class PistonEvents {

    private static final int SIZE = 16;
    /** Twelve pushed blocks and the head. */
    private static final int REACH = 13;
    /** How long a client may be moving a piston's blocks after the server wrote its event: the ping and three ticks. */
    private static final long NANOS = 2_000_000_000L;
    /** {@link #row}: half a block and half a player, and as far as the player may be from where it is taken to be. */
    private static final double BESIDE = 0.5D + 0.3D + 1.0D;

    private final int[] at = new int[SIZE * 3];
    private final long[] nanos = new long[SIZE];
    private int count;

    void clear() {
        count = 0;
    }

    /** In place of the oldest if there is no room. */
    public void add(int x, int y, int z, long now) {
        int i = 0;
        if (count < SIZE) {
            i = count++;
        } else {
            for (int k = 1; k < SIZE; k++) {
                if (nanos[k] < nanos[i]) {
                    i = k;
                }
            }
        }
        at[i * 3] = x;
        at[i * 3 + 1] = y;
        at[i * 3 + 2] = z;
        nanos[i] = now;
    }

    /** Whether one may be moving the block at {@code tick}. */
    boolean near(int x, int y, int z, long tick) {
        for (int i = 0; i < count; i++) {
            if (tick - nanos[i] < NANOS && Math.abs(x - at[i * 3]) <= REACH && Math.abs(y - at[i * 3 + 1]) <= REACH
                    && Math.abs(z - at[i * 3 + 2]) <= REACH) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether one may be moving a player who stands at {@code x, y, z}: along any axis, it is in the row of the blocks,
     * and the one at {@code ox, oy, oz} (NaN: nobody) does not stand in that row before it. What moves beside the row
     * (blocks that hang on slime) is not covered.
     */
    public boolean row(double x, double y, double z, double ox, double oy, double oz, long now) {
        for (int i = 0; i < count; i++) {
            if (now - nanos[i] >= NANOS) {
                continue;
            }
            double dx = x - at[i * 3] - 0.5D;
            double dy = height(y, at[i * 3 + 1]);
            double dz = z - at[i * 3 + 2] - 0.5D;
            if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) > REACH + BESIDE) {
                continue;
            }
            double bx = ox - at[i * 3] - 0.5D;
            double by = height(oy, at[i * 3 + 1]);
            double bz = oz - at[i * 3 + 2] - 0.5D;
            if (along(dx, dy, dz, bx, by, bz) || along(dy, dx, dz, by, bx, bz) || along(dz, dx, dy, bz, bx, by)) {
                return true;
            }
        }
        return false;
    }

    /** How far a player with its feet at {@code y} is above or below the middle of the block, 0 from head to feet. */
    private static double height(double y, int block) {
        double middle = y + 0.9D - block - 0.5D;
        return Math.copySign(Math.max(0.0D, Math.abs(middle) - 0.6D), middle);
    }

    /** {@code d} along the row and {@code side1}, {@code side2} beside it, and the same of the other player. */
    private static boolean along(double d, double side1, double side2, double other, double otherSide1,
                                 double otherSide2) {
        boolean between = other * d > 0.0D && Math.abs(other) < Math.abs(d) && Math.abs(otherSide1) <= 0.5D
                && Math.abs(otherSide2) <= 0.5D;
        return Math.abs(side1) <= BESIDE && Math.abs(side2) <= BESIDE && !between;
    }
}
