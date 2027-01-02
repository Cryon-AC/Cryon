package com.rajozost.anticheat.geometry;

/**
 * Look direction from yaw/pitch, reproducing the 1.8.9 client's {@code Entity.getVectorForRotation(pitch, yaw)}:
 * float arithmetic, the vanilla sine table and the same constant ({@code 0.017453292F}) for degrees to radians.
 * Newer clients (ViaVersion) build it with another formula: {@link #variant(int, int, float, float, Vec3)}.
 */
public final class LookVector {

    /**
     * Half a step of a 4096-entry sine table. Not a safe slack for other trig: {@link #fastMath} can differ from exact
     * trig by up to 3.2e-3 rad (its table truncates toward zero, LookVectorTest). Every look-based check therefore
     * tries {@link #vanilla}, {@link #fastMath}, {@link #precise} and {@link #modernFastMath} exactly ({@link #variant}).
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

    /**
     * Trig implementations a 1.8.9 client may use: {@link #vanilla}, {@link #fastMath}, {@link #precise},
     * {@link #modernFastMath}.
     */
    public static final int TRIG_VARIANTS = 4;

    /** {@link #vanilla} (0), {@link #fastMath} (1), {@link #precise} (2) or {@link #modernFastMath} (3). */
    public static Vec3 variant(int trig, float yaw, float pitch, Vec3 out) {
        switch (trig) {
            case 0:
                return vanilla(yaw, pitch, out);
            case 1:
                return fastMath(yaw, pitch, out);
            case 2:
                return precise(yaw, pitch, out);
            default:
                return modernFastMath(yaw, pitch, out);
        }
    }

    /** {@code getVectorForRotation} of 1.7-1.12.2: the formulas above. */
    public static final int FORMULA_LEGACY = 0;
    /** {@code Entity.calculateViewVector} of 1.13-1.21.10: no half turn, pitch not negated, float table index. */
    public static final int FORMULA_MODERN = 1;
    /** 1.21.11-26.3: {@link #FORMULA_MODERN} with the vanilla table indexed in double ({@link DoubleIndexMath}). */
    public static final int FORMULA_DOUBLE_INDEX = 2;
    /** 26.4+: the same with the nearest entry of the table ({@link DoubleIndexMath#nearestSin}). */
    public static final int FORMULA_NEAREST_INDEX = 3;

    /** {@link #variant(int, float, float, Vec3)} for the release's formula. */
    public static Vec3 variant(int formula, int trig, float yaw, float pitch, Vec3 out) {
        return formula == FORMULA_LEGACY ? variant(trig, yaw, pitch, out) : modern(formula, trig, yaw, pitch, out);
    }

    /**
     * {@code Entity.calculateViewVector(xRot, yRot)} of 1.13+: {@code (sin(-yaw) cos(pitch), -sin(pitch),
     * cos(-yaw) cos(pitch))}, the angles in float radians, through the given trig implementation.
     */
    public static Vec3 modern(int formula, int trig, float yaw, float pitch, Vec3 out) {
        float x = pitch * DEG_TO_RAD;
        float y = -yaw * DEG_TO_RAD;
        float cos = cos(formula, trig, y);
        float sin = sin(formula, trig, y);
        float cos1 = cos(formula, trig, x);
        float sin1 = sin(formula, trig, x);
        return out.set((double) (sin * cos1), (double) (-sin1), (double) (cos * cos1));
    }

    /** The vanilla sine table, read as the release of {@code formula} reads it. */
    public static float tableSin(int formula, float value) {
        if (formula < FORMULA_DOUBLE_INDEX) {
            return VanillaMath.sin(value);
        }
        return formula == FORMULA_DOUBLE_INDEX ? DoubleIndexMath.sin(value) : DoubleIndexMath.nearestSin(value);
    }

    /** {@link #tableSin} for the cosine. */
    public static float tableCos(int formula, float value) {
        if (formula < FORMULA_DOUBLE_INDEX) {
            return VanillaMath.cos(value);
        }
        return formula == FORMULA_DOUBLE_INDEX ? DoubleIndexMath.cos(value) : DoubleIndexMath.nearestCos(value);
    }

    /** The sine of the trig implementation ({@link #variant(int, float, float, Vec3)}), as the release reads its table. */
    public static float sin(int formula, int trig, float value) {
        switch (trig) {
            case 0:
                return tableSin(formula, value);
            case 1:
                return FastMath.sin(value);
            case 2:
                return (float) Math.sin(value);
            default:
                return formula < FORMULA_DOUBLE_INDEX ? ModernFastMath.sin(value) : ModernFastMath.doubleSin(value);
        }
    }

    /** {@link #sin(int, int, float)} for the cosine. */
    public static float cos(int formula, int trig, float value) {
        switch (trig) {
            case 0:
                return tableCos(formula, value);
            case 1:
                return FastMath.cos(value);
            case 2:
                return (float) Math.cos(value);
            default:
                return formula < FORMULA_DOUBLE_INDEX ? ModernFastMath.cos(value) : ModernFastMath.doubleCos(value);
        }
    }

    /** The same with OptiFine's "Fast Math" table ({@link FastMath}; also Badlion and BetterFps' Riven table). */
    public static Vec3 fastMath(float yaw, float pitch, Vec3 out) {
        float f = FastMath.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f1 = FastMath.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f2 = -FastMath.cos(-pitch * DEG_TO_RAD);
        float f3 = FastMath.sin(-pitch * DEG_TO_RAD);
        return out.set((double) (f1 * f2), (double) f3, (double) (f * f2));
    }

    /** The same with the newer Fast Math table Lunar ships ({@link ModernFastMath}). */
    public static Vec3 modernFastMath(float yaw, float pitch, Vec3 out) {
        float f = ModernFastMath.cos(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f1 = ModernFastMath.sin(-yaw * DEG_TO_RAD - (float) Math.PI);
        float f2 = -ModernFastMath.cos(-pitch * DEG_TO_RAD);
        float f3 = ModernFastMath.sin(-pitch * DEG_TO_RAD);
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
