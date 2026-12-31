package com.rajozost.anticheat.core.sight;

/**
 * Where the cube of the arrow path blocker stands: across the look, with nothing of it within {@code need} blocks of the eye.
 * The client clicks entities up to 3 blocks away and blocks up to 4.5, and refuses to build a block into a mob: from
 * {@link #CLEAR} blocks on, the cube is in the way of none of them. Allocates nothing.
 */
public final class PathCube {

    /** 4.5 to the block face, the diagonal of the block built on it, and the 1/32 blocks of the spawn packet. */
    public static final double CLEAR = 6.3D;
    /** The magma cube's size: a box 4.1 wide and high, which every chunk section a path passes near finds. */
    public static final int SIZE = 8;
    /** Half of that, for the releases that make it widest (0.52 a size). */
    public static final double HALF = SIZE * 0.52D / 2D;
    /** It is placed this much farther than it must be, so that a step forward does not move it again. */
    private static final double SLACK = 1D;
    /** Degrees the look may leave its middle by before it follows. */
    private static final double FOLLOWS = Math.cos(Math.toRadians(6D));
    private static final double STEP = 0.25D;

    private double x;
    private double y;
    private double z;

    public void place(double eyeX, double eyeY, double eyeZ, double yaw, double pitch, double need) {
        double flat = Math.cos(Math.toRadians(pitch));
        double lookX = -Math.sin(Math.toRadians(yaw)) * flat;
        double lookY = -Math.sin(Math.toRadians(pitch));
        double lookZ = Math.cos(Math.toRadians(yaw)) * flat;
        double ahead = need + SLACK + HALF;
        while (distance(lookX * ahead, lookY * ahead, lookZ * ahead) < need + SLACK) {
            ahead += STEP;
        }
        x = eyeX + lookX * ahead;
        y = eyeY + lookY * ahead;
        z = eyeZ + lookZ * ahead;
    }

    /** Still far enough from that eye, near enough, and in the middle of that look. */
    public boolean holds(double eyeX, double eyeY, double eyeZ, double yaw, double pitch, double need) {
        double dx = x - eyeX;
        double dy = y - eyeY;
        double dz = z - eyeZ;
        double off = distance(dx, dy, dz);
        if (off < need || off > need + 4D * SLACK) {
            return false;
        }
        double flat = Math.cos(Math.toRadians(pitch));
        double along = -dx * Math.sin(Math.toRadians(yaw)) * flat - dy * Math.sin(Math.toRadians(pitch))
                + dz * Math.cos(Math.toRadians(yaw)) * flat;
        return along >= FOLLOWS * Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Whether that point is within {@code by} blocks of it on every axis. */
    boolean near(double px, double py, double pz, double by) {
        return Math.abs(px - x) <= HALF + by && Math.abs(py - y) <= HALF + by && Math.abs(pz - z) <= HALF + by;
    }

    /** From an eye to the cube whose middle is that far from it. */
    private static double distance(double dx, double dy, double dz) {
        double x = Math.max(0D, Math.abs(dx) - HALF);
        double y = Math.max(0D, Math.abs(dy) - HALF);
        double z = Math.max(0D, Math.abs(dz) - HALF);
        return Math.sqrt(x * x + y * y + z * z);
    }

    public double x() {
        return x;
    }

    /** Its feet. */
    public double y() {
        return y - HALF;
    }

    public double z() {
        return z;
    }
}
