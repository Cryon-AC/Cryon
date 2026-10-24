package com.rajozost.anticheat.geometry;

/**
 * Look direction from yaw/pitch, reproducing the 1.8.9 client's {@code Entity.getVectorForRotation(pitch, yaw)}:
 * float arithmetic, the vanilla sine table and the same constant ({@code 0.017453292F}) for degrees to radians.
 */
public final class LookVector {

    /**
     * Angular slack used to cover trig implementations other than the vanilla table (OptiFine Fast Math). Half a step
     * of a 4096-entry table is about 7.7e-4 rad; this is rounded up. Provisional until measured against OptiFine.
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

    /** Same formula with exact {@link Math} trig, as a reference for tests and tolerance measurements. */
    public static Vec3 exact(double yaw, double pitch, Vec3 out) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRad);
        return out.set(-Math.sin(yawRad) * cosPitch, -Math.sin(pitchRad), Math.cos(yawRad) * cosPitch);
    }
}
