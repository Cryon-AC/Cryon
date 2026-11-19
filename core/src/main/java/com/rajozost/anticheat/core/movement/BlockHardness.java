package com.rajozost.anticheat.core.movement;

/**
 * Block hardness as the 1.8.9 client registers it ({@code Block.registerBlocks}, {@code setHardness}; -1
 * unbreakable), to tell whether a {@code C07} start can have broken a block at once on the client
 * ({@code PlayerControllerMP.clickBlock}: relative hardness of at least 1).
 */
public final class BlockHardness {

    /**
     * The fastest tool a survival client can dig with: a golden tool (12) with Efficiency V (+ 5 * 5 + 1),
     * {@code EntityPlayer.getToolDigEfficiency}.
     */
    static final float BEST_TOOL = 12.0F + 26.0F;

    private static final float[] HARDNESS = {
            0F, 1.5F, 0.6F, 0.5F, 2F, 2F, 0F, -1F, 100F, 100F,  // 0
            100F, 100F, 0.5F, 0.6F, 3F, 3F, 3F, 2F, 0.2F, 0.6F,  // 10
            0.3F, 3F, 3F, 3.5F, 0.8F, 0.8F, 0.2F, 0.7F, 0.7F, 0.5F,  // 20
            4F, 0F, 0F, 0.5F, 0.5F, 0.8F, -1F, 0F, 0F, 0F,  // 30
            0F, 3F, 5F, 2F, 2F, 2F, 0F, 1.5F, 2F, 50F,  // 40
            0F, 0F, 5F, 2F, 2.5F, 0F, 3F, 5F, 2.5F, 0F,  // 50
            0.6F, 3.5F, 3.5F, 1F, 3F, 0.4F, 0.7F, 2F, 1F, 0.5F,  // 60
            0.5F, 5F, 0.5F, 3F, 3F, 0F, 0F, 0.5F, 0.1F, 0.5F,  // 70
            0.2F, 0.4F, 0.6F, 0F, 2F, 2F, 1F, 0.4F, 0.5F, 0.3F,  // 80
            -1F, 1F, 0.5F, 0F, 0F, 0.3F, 3F, 0.75F, 1.5F, 0.2F,  // 90
            0.2F, 5F, 0.3F, 1F, 0F, 0F, 0.2F, 2F, 2F, 1.5F,  // 100
            0.6F, 0F, 2F, 2F, 2F, 0F, 5F, 0.5F, 2F, -1F,  // 110
            -1F, 3F, 3F, 0.3F, 0.3F, 2F, 2F, 0.2F, 0.8F, 3F,  // 120
            22.5F, 0F, 0F, 5F, 2F, 2F, 2F, -1F, 3F, 2F,  // 130
            0F, 0F, 0F, 0.5F, 1F, 5F, 2.5F, 0.5F, 0.5F, 0F,  // 140
            0F, 0.2F, 5F, 3F, 3F, 0.8F, 0.8F, 0.7F, 3.5F, 1.25F,  // 150
            0.3F, 0.2F, 2F, 2F, 2F, 0F, -1F, 5F, 1.5F, 0.3F,  // 160
            0.5F, 0.1F, 1.25F, 5F, 0.5F, 0F, 1F, 1F, 0.2F, 0.8F,  // 170
            0.8F, 2F, 2F, 2F, 2F, 2F, 2F, 2F, 2F, 2F,  // 180
            2F, 2F, 2F, 3F, 3F, 3F, 3F, 3F,  // 190
    };

    private BlockHardness() {
    }

    /**
     * True if a survival client with Haste amplifier {@code hasteAmplifier} (-1 for none) may break block {@code id}
     * at the {@code C07} start, with the best tool there is: {@code f * (1 + 0.2 * (amplifier + 1)) / hardness / 30}
     * reaches 1. Unknown ids may.
     */
    public static boolean mayBreakAtStart(int id, int hasteAmplifier) {
        if (id < 0 || id >= HARDNESS.length) {
            return true;
        }
        float hardness = HARDNESS[id];
        if (hardness < 0.0F) {
            return false;
        }
        float f = BEST_TOOL;
        if (hasteAmplifier >= 0) {
            f *= 1.0F + (float) (hasteAmplifier + 1) * 0.2F;
        }
        return f / hardness / 30.0F >= 1.0F;
    }
}
