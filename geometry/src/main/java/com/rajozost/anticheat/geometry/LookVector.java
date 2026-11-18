package com.rajozost.anticheat.geometry;

/**
 * Look direction from yaw/pitch, reproducing the 1.8.9 client's {@code Entity.getVectorForRotation(pitch, yaw)}:
 * float arithmetic, the vanilla sine table and the same constant ({@code 0.017453292F}) for degrees to radians.
 */
public final class LookVector {

    /**
     * Angular slack for checks that do not try every trig implementation (WallA). Note: {@link #fastMath} can differ
     * from exact trig by up to 3.2e-3 rad (its table truncates toward zero, LookVectorTest), more than this. Reach and
     * Hitbox therefore try {@link #vanilla}, {@link #fastMath} and {@link #precise} exactly instead.
     */
    public static final double FAST_MATH_TOLERANCE_RAD = 1.0e-3;

    private static final float DEG_TO_RAD = 0.017453292F;

    private LookVector() {
    }

    /** Writes the unit look vector for the given rotation into {@code out} using the vanilla table. */
    public static Vec3 vanilla(float yaw, float pitch, Vec3 out) {
        float f = VanillaMath.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f1 = VanillaMath.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f2 = -VanillaMath.cos(-pitch * DEG_TO_RAD);
        float f3 = VanillaMath.sin(-pitch * DEG_TO_RAD);
        return out.set((double) (f1 * f2), (double) f3, (double) (f * f2));
    }

    /** The same with OptiFine's "Fast Math" table ({@link FastMath}; also Lunar, Badlion and BetterFps' Riven table). */
    public static Vec3 fastMath(float yaw, float pitch, Vec3 out) {
        float f = FastMath.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f1 = FastMath.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f2 = -FastMath.cos(-pitch * DEG_TO_RAD);
        float f3 = FastMath.sin(-pitch * DEG_TO_RAD);
        return out.set((double) (f1 * f2), (double) f3, (double) (f * f2));
    }

    /**
     * The same float formula with {@link Math} sine and cosine rounded to float: mods that replace the table with an
     * accurate sine (BetterFps "java"/"taylors"). Every other accurate implementation lies within float rounding of it.
     */
    public static Vec3 precise(float yaw, float pitch, Vec3 out) {
        float yawRad = -yaw * DEG_TO_RAD - (float) Math.PI;
        float pitchRad = -pitch * DEG_TO_RAD;
        float f = (float) Math.cos(yawRad);
        float f1 = (float) Math.sin(yawRad);
        float f2 = -(float) Math.cos(pitchRad);
        float f3 = (float) Math.sin(pitchRad);
        return out.set((double) (f1 * f2), (double) f3, (double) (f * f2));
    }

    /** Same formula with exact {@link Math} trig, as a reference for tests and tolerance measurements. */
    public static Vec3 exact(double yaw, double pitch, Vec3 out) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRad);
        return out.set(-Math.sin(yawRad) * cosPitch, -Math.sin(pitchRad), Math.cos(yawRad) * cosPitch);
    }
}
