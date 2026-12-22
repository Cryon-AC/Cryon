package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.Arrays;

/**
 * Per-check mitigation settings ({@code checks.<id>.mitigate}; auto-ban is {@code BanRules}), indexed by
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
        /**
         * The fall damage a NoFall hid is dealt at the landing the prediction proves (GroundSpoofA), by the server
         * itself through the player's fall distance.
         */
        FALL_DAMAGE,
        /** No mitigation (the advantage cannot be undone after the fact). */
        NONE
    }

    private static final int CHECKS = CheckType.values().length;

    /** The default {@code checks.<id>.setback-vl}: the first confirmed violation sets back. */
    public static final int DEFAULT_SETBACK_VL = 1;

    private final boolean[] mitigate;
    private final int[] setbackVl;

    private Punishments(boolean[] mitigate, int[] setbackVl) {
        this.mitigate = mitigate;
        this.setbackVl = setbackVl;
    }

    public static Punishments defaults() {
        boolean[] mitigate = new boolean[CHECKS];
        Arrays.fill(mitigate, true);
        int[] setbackVl = new int[CHECKS];
        Arrays.fill(setbackVl, DEFAULT_SETBACK_VL);
        return new Punishments(mitigate, setbackVl);
    }

    public static Kind kind(CheckType type) {
        switch (type) {
            case GROUNDSPOOF_A:
                return Kind.FALL_DAMAGE;
            case TIMER_A:
            case SPEED_A:
            case SPEED_B:
            case SPEED_C:
            case FLY_A:
            case FLY_B:
            case STEP_A:
            case STEP_B:
            case PHASE_A:
            case PHASE_B:
            case PHASE_C:
            case PHASE_D:
            case PREDICTION_A:
            case NOSLOW_A:
            case INVENTORY_WALK_A:
            case BLINK_A:
            case BLINK_B:
            case BLINK_C:
            case BLINK_D:
            case BLINK_E:
            case BLINK_F:
                return Kind.SETBACK;
            case FASTBREAK_A:
            case FASTPLACE_A:
            case FASTPLACE_C:
            case FASTPLACE_B:
            case SCAFFOLD_A:
            case SCAFFOLD_B:
            case SCAFFOLD_C:
            case SCAFFOLD_D:
            case SCAFFOLD_E:
            case SCAFFOLD_F:
            case SCAFFOLD_G:
            case SCAFFOLD_H:
            case SCAFFOLD_I:
            case CLIENT_A:
            case CLIENT_B:
            case CLIENT_C:
            case CLIENT_D:
            case CLIENT_E:
            case CLIENT_F:
            case CLIENT_G:
            case CLIENT_H:
            case CLIENT_I:
            case INTERACT_A:
            case INTERACT_B:
            case INTERACT_C:
            case INTERACT_D:
            case INTERACT_E:
            case INTERACT_F:
            case CRYSTALAURA_A:
            case ANCHORAURA_A:
            case AUTOTOTEM_A:
            case AUTOFISH_A:
            case AUTOFISH_B:
            case JUMP_A:
            case SPRINT_A:
            case SPRINT_B:
            case SPRINT_C:
            case KILLAURA_H:
            case NUKER_A:
            case NUKER_B:
            case NUKER_C:
            case CHESTSTEALER_A:
            case CHESTSTEALER_B:
            case CHESTSTEALER_C:
            case AUTOPOT_A:
            case AUTOPOT_B:
            case AUTOPOT_C:
            case REFILL_A:
            case REFILL_B:
            case FASTEAT_A:
            case FASTBOW_A:
            case FASTBOW_B:
            case REGEN_A:
            case TOWER_A:
            case ANTIFIREBALL_A:
            case ANTIFIREBALL_B:
            case HORSEJUMP_A:
            case VEHICLE_A:
            case VEHICLE_B:
            case VEHICLE_C:
            case AUTORESPAWN_A:
            case TICKBASE_A:
            case TICKBASE_B:
            case BACKTRACK_F:
            case BACKTRACK_G:
            case VELOCITY_D:
            case VELOCITY_E:
            case VELOCITY_F:
            case VELOCITY_G:
            case VELOCITY_H:
            case VELOCITY_I:
            case VELOCITY_J:
            case KNOCKBACK_DELAY_C:
            case KNOCKBACK_DELAY_D:
            case KNOCKBACK_DELAY_E:
            case CRASHER_A:
            case CRASHER_B:
            case CRASHER_C:
            case CRASHER_D:
            case CRASHER_E:
            case CRASHER_F:
            case PACKETORDER_A:
            case PACKETORDER_B:
            case PACKETORDER_C:
            case PACKETORDER_D:
            case PACKETORDER_E:
            case AUTOBLOCK_A:
            case AUTOBLOCK_B:
            case CRITICALS_E:
                return Kind.NONE;
            default:
                return Kind.HITS;
        }
    }

    public boolean mitigate(CheckType type) {
        return mitigate[type.ordinal()];
    }

    public Punishments withMitigate(CheckType type, boolean value) {
        boolean[] next = mitigate.clone();
        next[type.ordinal()] = value;
        return new Punishments(next, setbackVl);
    }

    /**
     * {@code checks.<id>.setback-vl}: the confirmed violation of a {@link Kind#SETBACK} check (counted this session)
     * from which each one sets back; 1 = every one. PredictionA with {@code mitigation.setback-first-fail} sets back
     * on every failure while its own value is 1; a higher one replaces first-fail for it.
     */
    public int setbackVl(CheckType type) {
        return setbackVl[type.ordinal()];
    }

    /**
     * Whether a violation of a {@link Kind#SETBACK} check asks for the usual setback (mitigation on for the check):
     * from its {@code setback-vl}-th confirmed violation this session ({@code confirmedBefore} counts the ones before
     * this one), or, for PredictionA with {@code firstFail} while its own value is 1, on every failure.
     */
    public boolean setsBack(CheckType type, boolean confirmed, int confirmedBefore, boolean firstFail) {
        if (!mitigate(type)) {
            return false;
        }
        int vl = setbackVl(type);
        return confirmed && confirmedBefore + 1 >= vl
                || firstFail && type == CheckType.PREDICTION_A && vl == DEFAULT_SETBACK_VL;
    }

    /**
     * Whether a Blink failure sends the player back to where its held stall began (mitigation on for the check): on
     * every failure while the check's {@code setback-vl} is 1 (each one already passed BlinkB's proof or BlinkC/D's
     * repeated length), from its {@code setback-vl}-th confirmed violation otherwise, as {@link #setsBack}.
     */
    public boolean blinkSetsBack(CheckType type, boolean confirmed, int confirmedBefore) {
        if (!mitigate(type)) {
            return false;
        }
        int vl = setbackVl(type);
        return vl == DEFAULT_SETBACK_VL || confirmed && confirmedBefore + 1 >= vl;
    }

    public Punishments withSetbackVl(CheckType type, int value) {
        int[] next = setbackVl.clone();
        next[type.ordinal()] = Math.max(1, value);
        return new Punishments(mitigate, next);
    }

}
