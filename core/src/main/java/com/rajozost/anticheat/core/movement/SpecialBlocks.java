package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Rules of the 1.14+ blocks whose collision or effect depends on the player rather than only on the block state:
 * scaffolding, powder snow, the honey block and the soul speed blocks, each by the code of the release (decompiled
 * clients, {@code docs/CLIENT-1.9.md}). The motion they cause is in {@link SpecialMotion}.
 */
public final class SpecialBlocks {

    /** {@code 1.0E-5F} of {@code EntityCollisionContext.isAbove}, as the client widens it to double. */
    private static final double ABOVE_EPSILON = (double) 1.0E-5F;

    /** No collision box. */
    public static final int SHAPE_NONE = 0;
    /** A full cube. */
    public static final int SHAPE_FULL = 1;
    /** Scaffolding: the top slab (y 14-16) and the four 2x2 corner legs. */
    public static final int SHAPE_SCAFFOLDING_STABLE = 2;
    /** Scaffolding with nothing to stand on below: a slab 2/16 high at the bottom. */
    public static final int SHAPE_SCAFFOLDING_BOTTOM = 3;
    /** Powder snow under a player falling more than 2.5 blocks: 0.9 high. */
    public static final int SHAPE_POWDER_SNOW_FALLING = 4;

    /** Motion multiplier inside powder snow ({@code makeStuckInBlock}), like a cobweb's (0.25, 0.05, 0.25). */
    public static final double POWDER_SNOW_STUCK_XZ = (double) 0.9F;
    public static final double POWDER_SNOW_STUCK_Y = 1.5D;

    /** Fall distance above which powder snow holds a falling player at 0.9. */
    public static final float POWDER_SNOW_FALL = 2.5F;

    /** Height of the honey block's collision box (1/16 inset on the sides). */
    public static final double HONEY_HEIGHT = 0.9375D;
    public static final double HONEY_INSET = 0.0625D;
    /** {@code speedFactor} and {@code jumpFactor} of the honey block (1.15+). */
    public static final float HONEY_SPEED_FACTOR = 0.4F;
    public static final float HONEY_JUMP_FACTOR = 0.5F;

    /** Vertical motion of a climbing player that pushes into a wall or holds jump (ladders, powder snow). */
    public static final double CLIMB_UP = 0.2D;

    private SpecialBlocks() {
    }

    /**
     * Collision shape of scaffolding for a player ({@code ScaffoldingBlock.getCollisionShape}): standing on it (feet
     * above its top) and not sneaking gives the stable shape; else a scaffolding block that hangs ({@code distance} not
     * 0) and is a bottom piece gives the bottom slab to a player above the block below; else nothing. 1.14 tests the
     * sneaking pose, 1.15+ the sneak key ({@code isDescending}). A placement test (1.21.5+) sees nothing.
     */
    public static int scaffolding(double feetY, int blockY, boolean descending, int distance, boolean bottom) {
        if (feetY > (double) blockY + 1.0D - ABOVE_EPSILON && !descending) {
            return SHAPE_SCAFFOLDING_STABLE;
        }
        if (distance != 0 && bottom && feetY > (double) blockY - ABOVE_EPSILON) {
            return SHAPE_SCAFFOLDING_BOTTOM;
        }
        return SHAPE_NONE;
    }

    /**
     * Collision shape of powder snow for a player (1.17+, {@code PowderSnowBlock.getCollisionShape}): falling more than
     * 2.5 blocks gives a box 0.9 high; with leather boots, feet above the block and the sneak key up a full cube; else
     * nothing.
     */
    public static int powderSnow(float fallDistance, boolean leatherBoots, double feetY, int blockY,
                                 boolean descending) {
        if (fallDistance > POWDER_SNOW_FALL) {
            return SHAPE_POWDER_SNOW_FALLING;
        }
        if (leatherBoots && feetY > (double) blockY + 1.0D - ABOVE_EPSILON && !descending) {
            return SHAPE_FULL;
        }
        return SHAPE_NONE;
    }

    /**
     * Whether climbing (ladder) rules hold this tick: a climbable block, or (1.17+) powder snow at the feet with
     * leather boots, which lifts at {@link #CLIMB_UP} when pushing into a wall or holding jump.
     */
    public static boolean powderSnowClimbs(int protocol, boolean inPowderSnow, boolean leatherBoots) {
        return protocol >= Protocols.V1_17 && inPowderSnow && leatherBoots;
    }

    /**
     * A sneaking player stops sliding down a climbable block, but not inside scaffolding
     * ({@code LivingEntity.handleOnClimbable}).
     */
    public static boolean sneakHoldsOnClimb(boolean sneaking, boolean inScaffolding) {
        return sneaking && !inScaffolding;
    }

    /**
     * Block speed factor of a player on a soul speed block: up to 1.20.6 1.0 with Soul Speed on the boots, else the
     * block's own; from 1.21 {@code lerp(movement_efficiency, factor, 1.0)} (the attribute comes from the server).
     */
    public static float soulSpeedFactor(int protocol, float blockFactor, int soulSpeedLevel, double movementEfficiency) {
        if (protocol >= Protocols.V1_21) {
            float t = (float) movementEfficiency;
            return blockFactor + t * (1.0F - blockFactor);
        }
        return soulSpeedLevel > 0 ? 1.0F : blockFactor;
    }

    /**
     * The movement speed the server adds for Soul Speed (an attribute modifier the client receives): {@code 0.03F *
     * (1 + level * 0.35F)} up to 1.20.6, from 1.21 {@code 0.0405 + 0.0105 * (level - 1)}.
     */
    public static double soulSpeedBonus(int protocol, int level) {
        if (level <= 0) {
            return 0.0D;
        }
        if (protocol >= Protocols.V1_21) {
            return (double) (0.0405F + 0.0105F * (float) (level - 1));
        }
        return (double) (0.03F * (1.0F + (float) level * 0.35F));
    }
}
