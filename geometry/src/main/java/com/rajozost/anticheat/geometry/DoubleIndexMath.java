package com.rajozost.anticheat.geometry;

/**
 * Trigonometry as the 1.21.11+ client computes it ({@code Mth.sin(double)}): the 65536-entry float table of
 * {@link VanillaMath}, built as {@code (float) Math.sin(i / 10430.378350470453)} and indexed in double,
 * {@code (int)((long)(angle * 10430.378350470453) & 65535)}. Up to 1.21.10 the index is the float product
 * {@code (int)(angle * 10430.378F)}, which rounds to a neighbouring entry for some angles. From 26.4 it takes the nearest
 * entry instead of the one below, mirrors negative angles, and the sine of a half turn is 0 ({@link #nearestSin}).
 */
public final class DoubleIndexMath {

    private static final double SCALE = 10430.378350470453D;
    private static final int HALF_TURN = 32768;
    private static final float[] SIN_TABLE = new float[65536];

    static {
        for (int i = 0; i < SIN_TABLE.length; ++i) {
            SIN_TABLE[i] = (float) Math.sin((double) i / SCALE);
        }
    }

    private DoubleIndexMath() {
    }

    public static float sin(double value) {
        return SIN_TABLE[(int) ((long) (value * SCALE) & 65535L)];
    }

    public static float cos(double value) {
        return SIN_TABLE[(int) ((long) (value * SCALE + 16384.0D) & 65535L)];
    }

    /** {@code Mth.sin(double)} from 26.4. */
    public static float nearestSin(double value) {
        return value >= 0.0D ? nearest(value * SCALE) : -nearest(-value * SCALE);
    }

    /** {@code Mth.cos(double)} from 26.4. */
    public static float nearestCos(double value) {
        return nearest((value >= 0.0D ? value : -value) * SCALE + 16384.0D);
    }

    private static float nearest(double index) {
        int i = (int) ((long) (index + 0.5D) & 65535L);
        return i == HALF_TURN ? 0.0F : SIN_TABLE[i]; // the table's own entry there is 1.2e-16
    }
}
