package com.rajozost.anticheat.geometry;

/**
 * Trigonometry exactly as the 1.8.9 client computes it ({@code MathHelper.sin/cos}): a 65536-entry float table
 * indexed by {@code (int)(angle * 10430.378F)}. Using the table instead of {@link Math#sin} matters because the
 * client's look vector is built from these values, and the error of the table is not negligible at reach distance.
 *
 * <p>OptiFine's "Fast Math" option replaces the table with a coarser one. That variant is not modelled here; callers
 * cover it with an angular tolerance (see {@link LookVector#FAST_MATH_TOLERANCE_RAD}).
 */
public final class VanillaMath {

    private static final float[] SIN_TABLE = new float[65536];

    static {
        for (int i = 0; i < SIN_TABLE.length; ++i) {
            SIN_TABLE[i] = (float) Math.sin((double) i * Math.PI * 2.0D / 65536.0D);
        }
    }

    private VanillaMath() {
    }

    public static float sin(float value) {
        return SIN_TABLE[(int) (value * 10430.378F) & 65535];
    }

    public static float cos(float value) {
        return SIN_TABLE[(int) (value * 10430.378F + 16384.0F) & 65535];
    }
}
