package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Mitigation;

import java.util.Arrays;

/**
 * Per-check mitigation settings ({@code checks.<id>.mitigate}; auto-ban is {@code BanRules}), indexed by
 * {@link CheckType#ordinal()}. Immutable: replaced as a whole when one changes, so network threads read it without
 * locks.
 */
public final class Punishments {

    private static final int CHECKS = CheckType.values().length;

    /** The default {@code checks.<check>.setback-vl}: the first confirmed violation sets back. */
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

    public boolean mitigate(CheckType type) {
        return mitigate[type.ordinal()];
    }

    public Punishments withMitigate(CheckType type, boolean value) {
        boolean[] next = mitigate.clone();
        next[type.ordinal()] = value;
        return new Punishments(next, setbackVl);
    }

    /**
     * {@code checks.<check>.setback-vl}: the confirmed violation of a {@link Mitigation#SETBACK} check (counted this session)
     * from which each one sets back; 1 = every one. PredictionA with {@code mitigation.setback-first-fail} sets back on
     * every failure while its own value is 1; a higher one replaces first-fail for it.
     */
    public int setbackVl(CheckType type) {
        return setbackVl[type.ordinal()];
    }

    /**
     * Whether a violation of a {@link Mitigation#SETBACK} check asks for the usual setback (mitigation on for the check): from
     * its {@code setback-vl}-th confirmed violation this session ({@code confirmedBefore} counts the ones before this
     * one), or, for PredictionA with {@code firstFail} while its own value is 1, on every failure.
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
     * every failure while the check's {@code setback-vl} is 1 (each one already passed BlinkB's proof or BlinkD's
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
