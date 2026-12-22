package com.rajozost.anticheat.core.punish;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * Immutable auto-ban rules ({@code punishment.*} and {@code checks.<id>.ban-vl}/{@code ban-weight}), read by
 * {@link BanTracker} on network threads. Replaced as a whole when one value changes.
 *
 * <h2>Simple</h2>
 * A check that reaches its {@code ban-vl} bans: confirmed violations (red {@code !}) by default, or every flag with
 * {@link #countFlags}. 0 = never.
 *
 * <h2>Advanced</h2>
 * One score per player. A confirmed violation adds the check's {@code ban-weight}, an unconfirmed flag
 * {@code weight * flagFactor}. The score halves every {@code halfLife}, so slow and occasional flags never add up to a
 * ban while a burst does. A flag from a check whose family differs from those already in the score is worth
 * {@code 1 + comboBonus} per other family (up to 3): cheats rarely trip only one family. Ban at {@link #banScore}.
 */
public final class BanRules {

    public enum Mode {
        SIMPLE, ADVANCED;

        /** {@code simple}/{@code advanced}, case-insensitive; null for anything else. */
        public static Mode parse(String value) {
            for (Mode m : values()) {
                if (m.name().equalsIgnoreCase(value == null ? "" : value.trim())) {
                    return m;
                }
            }
            return null;
        }
    }

    private static final int CHECKS = CheckType.values().length;

    /** Default confirmed violations of one check before a simple-mode ban. */
    public static final int DEFAULT_BAN_VL = 20;
    public static final double DEFAULT_BAN_SCORE = 100.0D;
    public static final double DEFAULT_HALF_LIFE_MINUTES = 10.0D;
    public static final double DEFAULT_FLAG_FACTOR = 0.0D;
    public static final double DEFAULT_COMBO_BONUS = 0.25D;
    /** Ban counters and score are forgotten after this long without a flag (also across rejoins). */
    public static final long DEFAULT_MEMORY_MINUTES = 30L;

    /** A confirmed violation of one of these is close to proof: four make a ban at the default score. */
    private static final double WEIGHT_EXACT = 25.0D;
    /** Statistical or environment-dependent checks: seven confirmed violations make a ban. */
    private static final double WEIGHT_STATISTICAL = 15.0D;

    public static final BanRules DEFAULT = new BanRules(Mode.SIMPLE, false, defaultBanVls(), defaultWeights(),
            DEFAULT_BAN_SCORE, DEFAULT_HALF_LIFE_MINUTES, DEFAULT_FLAG_FACTOR, DEFAULT_COMBO_BONUS,
            DEFAULT_MEMORY_MINUTES);

    public final Mode mode;
    /** Simple mode: every flag counts towards {@code ban-vl}, not only confirmed violations. */
    public final boolean countFlags;
    public final double banScore;
    public final double halfLifeMinutes;
    public final double flagFactor;
    public final double comboBonus;
    public final long memoryMinutes;
    final long halfLifeNanos;
    final long memoryNanos;
    private final int[] banVl;
    private final double[] weight;

    public BanRules(Mode mode, boolean countFlags, int[] banVl, double[] weight, double banScore,
                    double halfLifeMinutes, double flagFactor, double comboBonus, long memoryMinutes) {
        if (banVl.length != CHECKS || weight.length != CHECKS) {
            throw new IllegalArgumentException("one ban-vl and weight per check");
        }
        this.mode = mode;
        this.countFlags = countFlags;
        this.banVl = banVl.clone();
        this.weight = weight.clone();
        for (int i = 0; i < CHECKS; i++) {
            this.banVl[i] = Math.max(0, this.banVl[i]);
            this.weight[i] = Math.max(0.0D, this.weight[i]);
        }
        this.banScore = Math.max(1.0D, banScore);
        this.halfLifeMinutes = Math.max(0.1D, halfLifeMinutes);
        this.flagFactor = Math.max(0.0D, Math.min(1.0D, flagFactor));
        this.comboBonus = Math.max(0.0D, comboBonus);
        this.memoryMinutes = Math.max(1L, memoryMinutes);
        this.halfLifeNanos = (long) (this.halfLifeMinutes * 60e9);
        this.memoryNanos = TimeUnit.MINUTES.toNanos(this.memoryMinutes);
    }

    /**
     * Points per confirmed violation in advanced mode. Log-only and unmeasured checks (KnockbackDisplace, BlinkA, Step,
     * FastPlaceA, AutoClickerD, Scaffold, Interact) get 0, as their {@code ban-vl} is 0.
     */
    public static double defaultWeight(CheckType type) {
        switch (type) {
            case REACH_A:
            case REACH_B:
            case HITBOX_A:
            case KILLAURA_A:
            case KILLAURA_B:
            case CRITICALS_A:
            case CRITICALS_B:
            case FLY_A:
            case PINGSPOOF_A:
            case PINGSPOOF_B:
            case BADPACKETS_A:
            case FASTPLACE_B:
            case TIMER_A:
                return WEIGHT_EXACT;
            case KNOCKBACK_DISPLACE_A:
            case KNOCKBACK_DISPLACE_B:
            case KNOCKBACK_DISPLACE_C:
            case BLINK_A:
            case STEP_A:
            case STEP_B:
            case PHASE_A:
            case PHASE_B:
            case PHASE_C:
            case PHASE_D:
            case PREDICTION_A:
            case VELOCITY_D:
            case JUMP_A:
            case SPRINT_A:
            case SPRINT_B:
            case SPRINT_C:
            case KILLAURA_H:
            case KILLAURA_I:
            case KILLAURA_J:
            case REACH_C:
            case KILLAURA_M:
            case KILLAURA_N:
            case GROUNDSPOOF_A:
            case GROUNDSPOOF_B:
            case CRITICALS_E:
            case FASTPLACE_A:
            case FASTPLACE_C:
            case AUTOCLICKER_D:
            case AUTOCLICKER_E:
            case AUTOCLICKER_F:
            case AUTOCLICKER_G:
            case AUTOCLICKER_H:
            case AUTOCLICKER_I:
            case AUTOCLICKER_J:
            case AUTOTOOL_A:
            case AUTOTOOL_B:
            case FASTLADDER_A:
            case SCAFFOLD_A:
            case SCAFFOLD_B:
            case SCAFFOLD_C:
            case SCAFFOLD_D:
            case SCAFFOLD_E:
            case SCAFFOLD_F:
            case SCAFFOLD_G:
            case SCAFFOLD_H:
            case SCAFFOLD_I:
            case INTERACT_A:
            case INTERACT_B:
            case INTERACT_C:
            case INTERACT_D:
            case INTERACT_E:
            case INTERACT_F:
            case CRYSTALAURA_A:
            case ANCHORAURA_A:
            case AUTOTOTEM_A:
            case CLIENT_A:
            case CLIENT_B:
            case CLIENT_C:
            case CLIENT_D:
            case CLIENT_E:
            case CLIENT_F:
            case CLIENT_G:
            case CLIENT_H:
            case CLIENT_I:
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
            case TICKBASE_A:
            case TICKBASE_B:
            case BACKTRACK_F:
            case BACKTRACK_G:
            case FAKELAG_D:
            case KILLAURA_G:
            case BADPACKETS_I:
            case BADPACKETS_J:
            case BADPACKETS_K:
            case BADPACKETS_L:
            case BADPACKETS_M:
            case BADPACKETS_N:
            case BADPACKETS_O:
            case BADPACKETS_P:
            case BADPACKETS_Q:
            case BADPACKETS_R:
            case BADPACKETS_S:
            case BADPACKETS_T:
            case BADPACKETS_U:
            case BADPACKETS_V:
            case BADPACKETS_W:
            case BADPACKETS_X:
            case BADPACKETS_Y:
            case WTAP_B:
            case WTAP_C:
            case PINGSPOOF_E:
            case PINGSPOOF_F:
            case PINGSPOOF_G:
            case PINGSPOOF_H:
            case KILLAURA_K:
            case AUTOFISH_B:
            case VELOCITY_E:
            case VELOCITY_F:
            case VELOCITY_G:
            case VELOCITY_H:
            case VELOCITY_I:
            case VELOCITY_J:
            case KNOCKBACK_DELAY_C:
            case KNOCKBACK_DELAY_D:
            case KNOCKBACK_DELAY_E:
            case ANTIFIREBALL_A:
            case ANTIFIREBALL_B:
            case HORSEJUMP_A:
            case VEHICLE_A:
            case VEHICLE_B:
            case VEHICLE_C:
            case AUTORESPAWN_A:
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
                return 0.0D;
            default:
                return WEIGHT_STATISTICAL;
        }
    }

    /** Simple-mode default: {@link #DEFAULT_BAN_VL}, 0 for the checks {@link #defaultWeight} leaves out. */
    public static int defaultBanVl(CheckType type) {
        return defaultWeight(type) > 0 ? DEFAULT_BAN_VL : 0;
    }

    private static int[] defaultBanVls() {
        int[] v = new int[CHECKS];
        for (CheckType t : CheckType.values()) {
            v[t.ordinal()] = defaultBanVl(t);
        }
        return v;
    }

    private static double[] defaultWeights() {
        double[] w = new double[CHECKS];
        for (CheckType t : CheckType.values()) {
            w[t.ordinal()] = defaultWeight(t);
        }
        return w;
    }

    public int banVl(CheckType type) {
        return banVl[type.ordinal()];
    }

    public double weight(CheckType type) {
        return weight[type.ordinal()];
    }

    public BanRules withBanVl(CheckType type, int value) {
        int[] next = banVl.clone();
        next[type.ordinal()] = value;
        return new BanRules(mode, countFlags, next, weight, banScore, halfLifeMinutes, flagFactor, comboBonus,
                memoryMinutes);
    }

    public BanRules withWeight(CheckType type, double value) {
        double[] next = weight.clone();
        next[type.ordinal()] = value;
        return new BanRules(mode, countFlags, banVl, next, banScore, halfLifeMinutes, flagFactor, comboBonus,
                memoryMinutes);
    }

    public BanRules withMode(Mode value) {
        return new BanRules(value, countFlags, banVl, weight, banScore, halfLifeMinutes, flagFactor, comboBonus,
                memoryMinutes);
    }

    public BanRules withCountFlags(boolean value) {
        return new BanRules(mode, value, banVl, weight, banScore, halfLifeMinutes, flagFactor, comboBonus,
                memoryMinutes);
    }

    public BanRules withScoring(double score, double halfLife, double flags, double combo, long memory) {
        return new BanRules(mode, countFlags, banVl, weight, score, halfLife, flags, combo, memory);
    }

    @Override
    public String toString() {
        return "mode=" + mode + " countFlags=" + countFlags + " banScore=" + banScore + " halfLife=" + halfLifeMinutes
                + "min flagFactor=" + flagFactor + " comboBonus=" + comboBonus + " memory=" + memoryMinutes
                + "min banVl=" + Arrays.toString(banVl);
    }
}
