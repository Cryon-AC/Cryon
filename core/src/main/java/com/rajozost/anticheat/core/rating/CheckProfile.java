package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.punish.BanRules;

/**
 * What one flag of a check is worth as evidence of cheating: how reliable the check is (from the auto-ban class of
 * {@link BanRules#defaultWeight}), the magnitude at which the check gives a flag full weight, and whether a bad
 * connection alone can make it fail. Static tables, no allocation.
 */
public final class CheckProfile {

    private static final int CHECKS = CheckType.values().length;
    private static final double[] CLEAR_AT = new double[CHECKS];
    private static final boolean[] LAG_SENSITIVE = new boolean[CHECKS];

    static {
        // The magnitude at which each check's own buffer gives a failure full weight (its FULL_WEIGHT_AT); 0 for
        // pattern and protocol checks, where the magnitude is not a distance beyond a limit.
        clear(0.25D, CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B,
                CheckType.KILLAURA_D);
        clear(200.0D, CheckType.BACKTRACK_A, CheckType.BACKTRACK_B, CheckType.BACKTRACK_C, CheckType.FAKELAG_A,
                CheckType.KNOCKBACK_DELAY_A, CheckType.KNOCKBACK_DELAY_B);
        clear(2000.0D, CheckType.BLINK_A, CheckType.BLINK_B, CheckType.BADPACKETS_B);
        clear(20.0D, CheckType.FAKELAG_C, CheckType.PINGSPOOF_A);
        clear(0.2D, CheckType.VELOCITY_A, CheckType.VELOCITY_B, CheckType.VELOCITY_C, CheckType.FLY_A,
                CheckType.FLY_B, CheckType.STEP_A, CheckType.STEP_B);
        clear(5.0D, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_C);
        clear(0.1D, CheckType.KEEPSPRINT_A, CheckType.KEEPSPRINT_B);
        clear(0.05D, CheckType.NOSLOW_A, CheckType.SPEED_A, CheckType.SPEED_B);
        clear(45.0D, CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B);
        clear(1.0D, CheckType.FASTBREAK_A, CheckType.SCAFFOLD_C);
        clear(0.5D, CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B);
        clear(25.0D, CheckType.CRITICALS_C);
        // A connection that stalls or bursts can make these fail without a cheat; the rest either do not depend on
        // timing or prove the connection worked while the packets were held (BlinkB/C/D, FakeLagC, BacktrackA/C).
        lagSensitive(CheckType.TIMER_B, CheckType.BLINK_A, CheckType.FAKELAG_A, CheckType.FAKELAG_B,
                CheckType.BACKTRACK_B, CheckType.KNOCKBACK_DELAY_A, CheckType.KNOCKBACK_DELAY_B,
                CheckType.VELOCITY_A, CheckType.VELOCITY_B, CheckType.VELOCITY_C, CheckType.BADPACKETS_B,
                CheckType.CRITICALS_C, CheckType.CRITICALS_D, CheckType.KEEPSPRINT_A, CheckType.KEEPSPRINT_B);
    }

    private CheckProfile() {
    }

    private static void clear(double at, CheckType... types) {
        for (CheckType t : types) {
            CLEAR_AT[t.ordinal()] = at;
        }
    }

    private static void lagSensitive(CheckType... types) {
        for (CheckType t : types) {
            LAG_SENSITIVE[t.ordinal()] = true;
        }
    }

    /** Magnitude of a clear (full-weight) failure, or 0 for a pattern/protocol check. */
    public static double clearAt(CheckType type) {
        return CLEAR_AT[type.ordinal()];
    }

    /** True if lag or packet loss alone can make this check fail. */
    public static boolean lagSensitive(CheckType type) {
        return LAG_SENSITIVE[type.ordinal()];
    }

    /** Evidence per confirmed flag: 1.0 near-proof checks, 0.6 statistical ones, 0.3 log-only/unmeasured ones. */
    public static double reliability(CheckType type) {
        double w = BanRules.defaultWeight(type);
        return w >= 25.0D ? 1.0D : w > 0.0D ? 0.6D : 0.3D;
    }

    /** The highest share of the rating one family of this check can give on its own. */
    public static double cap(CheckType type) {
        double r = reliability(type);
        return r >= 1.0D ? 0.99D : r >= 0.6D ? 0.9D : 0.6D;
    }
}
