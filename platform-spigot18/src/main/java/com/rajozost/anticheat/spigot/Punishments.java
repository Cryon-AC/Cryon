package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.Arrays;

/**
 * Per-check punishment settings ({@code checks.<id>.mitigate} and {@code checks.<id>.ban-vl}), indexed by
 * {@link CheckType#ordinal()}. Immutable: replaced as a whole when one changes, so network threads read it without
 * locks.
 */
public final class Punishments {

    /** What a confirmed violation of a check does to the player while mitigation is on. */
    public enum Kind {
        /** The player's attacks are dropped for {@code mitigation.cancel-hits-ms}. */
        HITS,
        /** The player is set back to the last position no movement check failed at. */
        SETBACK,
        /** No mitigation (the advantage cannot be undone after the fact). */
        NONE
    }

    /** Confirmed violations of one check in one session before auto-ban. */
    public static final int DEFAULT_BAN_VL = 20;

    private static final int CHECKS = CheckType.values().length;

    private final boolean[] mitigate;
    private final int[] banVl;

    private Punishments(boolean[] mitigate, int[] banVl) {
        this.mitigate = mitigate;
        this.banVl = banVl;
    }

    public static Punishments defaults() {
        boolean[] mitigate = new boolean[CHECKS];
        Arrays.fill(mitigate, true);
        int[] banVl = new int[CHECKS];
        Arrays.fill(banVl, DEFAULT_BAN_VL);
        return new Punishments(mitigate, banVl);
    }

    public static Kind kind(CheckType type) {
        switch (type) {
            case TIMER_A:
            case SPEED_A:
            case SPEED_B:
            case FLY_A:
            case FLY_B:
            case STEP_A:
            case STEP_B:
            case NOSLOW_A:
            case INVENTORY_WALK_A:
            case BLINK_A:
            case BLINK_B:
            case BLINK_C:
                return Kind.SETBACK;
            case FASTBREAK_A:
            case FASTPLACE_A:
            case FASTPLACE_B:
            case SCAFFOLD_A:
            case SCAFFOLD_B:
            case SCAFFOLD_C:
                return Kind.NONE;
            default:
                return Kind.HITS;
        }
    }

    public boolean mitigate(CheckType type) {
        return mitigate[type.ordinal()];
    }

    /** Confirmed violations before auto-ban; 0 = never. */
    public int banVl(CheckType type) {
        return banVl[type.ordinal()];
    }

    public Punishments withMitigate(CheckType type, boolean value) {
        boolean[] next = mitigate.clone();
        next[type.ordinal()] = value;
        return new Punishments(next, banVl);
    }

    public Punishments withBanVl(CheckType type, int value) {
        int[] next = banVl.clone();
        next[type.ordinal()] = Math.max(0, value);
        return new Punishments(mitigate, next);
    }
}
