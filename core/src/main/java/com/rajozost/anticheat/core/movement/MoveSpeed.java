package com.rajozost.anticheat.core.movement;

import java.util.UUID;

/**
 * The client's {@code generic.movementSpeed} attribute ({@code EntityLivingBase.getAIMoveSpeed}): the base and the
 * modifiers from the server's last {@code S20}, with the sprint and potion modifiers kept apart because the client sets
 * those itself ({@code setSprinting}, {@code Potion.applyAttributesModifiersToEntity}). Value as
 * {@code ModifiableAttributeInstance.computeValue}: add (op 0), multiply the base (op 1), multiply the total (op 2).
 */
public final class MoveSpeed {

    /** {@code EntityLivingBase.sprintingSpeedBoostModifierUUID}, 1.21+ {@code minecraft:sprinting}. */
    public static final UUID SPRINT = new UUID(0x662A6B8DDA3E4C1CL, 0x881396EA6097278DL);
    static final long SPRINT_MOST = SPRINT.getMostSignificantBits();
    static final long SPRINT_LEAST = SPRINT.getLeastSignificantBits();
    /** {@code LivingEntity.SPEED_MODIFIER_POWDER_SNOW}, 1.17+ (1.21+: {@code minecraft:powder_snow}). */
    public static final UUID FROST = new UUID(0x1EAF83FF72074596L, 0xB37AD7A07B3EC4CEL);
    static final long FROST_MOST = FROST.getMostSignificantBits();
    static final long FROST_LEAST = FROST.getLeastSignificantBits();
    /** {@code Potion.moveSpeed} and {@code Potion.moveSlowdown} modifier UUIDs. */
    static final long SPEED_MOST = 0x91AEAA56376B4498L;
    static final long SPEED_LEAST = 0x935B2F7F68070635L;
    static final long SLOW_MOST = 0x7107DE5E7CE84030L;
    static final long SLOW_LEAST = 0x940E514C1F160890L;
    static final double SPRINT_AMOUNT = 0.30000001192092896D;
    static final double SPEED_AMOUNT = 0.20000000298023224D;
    static final double SLOW_AMOUNT = -0.15000000596046448D;
    private static final int MAX_OTHERS = 16;

    private double base = 0.10000000149011612D;
    private double add;
    private double multiplyBase;
    private final double[] totals = new double[MAX_OTHERS];
    private int totalCount;
    /** The last S20 held the sprint modifier. */
    private boolean serverSprint;

    /** Applies an {@code S20}: everything but the sprint and potion modifiers is kept for {@link #value}. */
    public void apply(double base, long[] most, long[] least, double[] amounts, int[] ops) {
        this.base = base;
        add = 0.0D;
        multiplyBase = 0.0D;
        totalCount = 0;
        serverSprint = false;
        for (int i = 0; i < amounts.length; i++) {
            if (most[i] == SPRINT_MOST && least[i] == SPRINT_LEAST) {
                serverSprint = true;
                continue;
            }
            if ((most[i] == SPEED_MOST && least[i] == SPEED_LEAST) || (most[i] == SLOW_MOST && least[i] == SLOW_LEAST)) {
                continue;
            }
            switch (ops[i]) {
                case 0:
                    add += amounts[i];
                    break;
                case 1:
                    multiplyBase += amounts[i];
                    break;
                default:
                    if (totalCount < MAX_OTHERS) {
                        totals[totalCount++] = amounts[i];
                    }
                    break;
            }
        }
    }

    /** True if the server's last S20 had the sprint modifier. */
    public boolean serverSprint() {
        return serverSprint;
    }

    /**
     * The attribute as the client's {@code getAIMoveSpeed} returns it. {@code speed} and {@code slowness} are the
     * effect amplifiers + 1 (0 without the effect).
     */
    public float value(boolean sprinting, int speed, int slowness) {
        double d0 = base + add;
        double d1 = d0 + d0 * multiplyBase;
        for (int i = 0; i < totalCount; i++) {
            d1 *= 1.0D + totals[i];
        }
        if (speed > 0) {
            d1 *= 1.0D + SPEED_AMOUNT * (double) speed;
        }
        if (slowness > 0) {
            d1 *= 1.0D + SLOW_AMOUNT * (double) slowness;
        }
        if (sprinting) {
            d1 *= 1.0D + SPRINT_AMOUNT;
        }
        return (float) d1;
    }
}
