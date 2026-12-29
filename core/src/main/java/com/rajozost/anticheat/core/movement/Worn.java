package com.rajozost.anticheat.core.movement;

/**
 * What a player on a modern server wears that its client asks its armor for as it moves, in one number: leather boots,
 * and up to 1.20.6 three enchantments, which are attributes of the server's from 1.21 on.
 */
public final class Worn {

    /** Leather boots, which carry it over powder snow. */
    public static final int LEATHER = 1;
    /** Soul Speed on its boots. */
    public static final int SOUL_SPEED = 1 << 1;
    /** Aqua Affinity on its helmet. */
    public static final int AQUA_AFFINITY = 1 << 7;
    private static final int STRIDER_SHIFT = 2;
    private static final int SNEAK_SHIFT = 4;
    /** The level of Swift Sneak on its leggings. */
    public static final int SNEAK = 7 << SNEAK_SHIFT;

    /** Levels above these change nothing. */
    private static final int STRIDER_LEVELS = 3;
    private static final int SNEAK_LEVELS = 5;

    private Worn() {
    }

    public static int of(boolean leather, int soulSpeed, int depthStrider, int swiftSneak) {
        return (leather ? LEATHER : 0) | (soulSpeed > 0 ? SOUL_SPEED : 0)
                | level(depthStrider, STRIDER_LEVELS) << STRIDER_SHIFT | level(swiftSneak, SNEAK_LEVELS) << SNEAK_SHIFT;
    }

    private static int level(int level, int most) {
        return Math.max(0, Math.min(most, level));
    }

    /** The level on its boots, 3 at the most. */
    public static int depthStrider(int worn) {
        return worn >> STRIDER_SHIFT & 3;
    }

    /** {@code LocalPlayer.aiStep}: what a sneak leaves of the keys. */
    static float sneakSpeed(int worn) {
        return Math.min(1.0F, 0.3F + (float) ((worn & SNEAK) >> SNEAK_SHIFT) * 0.15F);
    }
}
