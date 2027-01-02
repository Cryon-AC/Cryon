// Copyright (C) GrimAC contributors (https://github.com/GrimAnticheat/Grim), GPL-3.0
package com.rajozost.anticheat.geometry;

/**
 * The newer OptiFine "Fast Math" sine, which some 1.8.9 clients (Lunar) ship: a 4096-entry table of
 * {@code sin(i * 2pi / 4096)} rounded to 8 decimals, indexed by a truncated cast, cosine a quarter table later.
 * Unlike {@link FastMath} the entries are not taken half a step in and the right angles are not patched. From 1.21.11 on,
 * where the angle is a double ({@link DoubleIndexMath}), so is the index.
 */
public final class ModernFastMath {

    private static final float[] SIN_TABLE_FAST = new float[4096];
    private static final float RAD_TO_INDEX = round(651.8986469044033D);

    static {
        for (int i = 0; i < 4096; ++i) {
            SIN_TABLE_FAST[i] = round(Math.sin((double) i * Math.PI * 2.0D / 4096.0D));
        }
    }

    private ModernFastMath() {
    }

    public static float sin(float f) {
        return SIN_TABLE_FAST[(int) (f * RAD_TO_INDEX) & 4095];
    }

    public static float cos(float f) {
        return SIN_TABLE_FAST[(int) (f * RAD_TO_INDEX + 1024.0F) & 4095];
    }

    static float doubleSin(double value) {
        return SIN_TABLE_FAST[(int) (value * RAD_TO_INDEX) & 4095];
    }

    static float doubleCos(double value) {
        return SIN_TABLE_FAST[(int) (value * RAD_TO_INDEX + 1024.0D) & 4095];
    }

    private static float round(double d) {
        return (float) ((double) Math.round(d * 1.0E8D) / 1.0E8D);
    }
}
