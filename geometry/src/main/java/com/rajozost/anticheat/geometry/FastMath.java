package com.rajozost.anticheat.geometry;

/**
 * OptiFine's "Fast Math" sine for 1.8 clients (also used by Badlion): a 4096-entry table indexed by a truncated cast,
 * with the four right angles exact. Lunar uses the newer table: {@link ModernFastMath}.
 *
 * <p>Table and lookups after GrimAC's {@code LegacyFastMath} (https://github.com/GrimAnticheat/Grim, GPL-3.0), which
 * reproduces OptiFine's 1.8 {@code MathHelper}.
 */
public final class FastMath {

    private static final float[] SIN_TABLE_FAST = new float[4096];

    static {
        for (int i = 0; i < 4096; ++i) {
            SIN_TABLE_FAST[i] = (float) Math.sin((double) (((float) i + 0.5F) / 4096.0F * ((float) Math.PI * 2.0F)));
        }
        for (int i = 0; i < 360; i += 90) {
            SIN_TABLE_FAST[(int) ((float) i * 11.377778F) & 4095] = (float) Math.sin((double) ((float) i * 0.017453292F));
        }
    }

    private FastMath() {
    }

    public static float sin(float f) {
        return SIN_TABLE_FAST[(int) (f * 651.8986F) & 4095];
    }

    public static float cos(float f) {
        return SIN_TABLE_FAST[(int) ((f + ((float) Math.PI / 2.0F)) * 651.8986F) & 4095];
    }
}
