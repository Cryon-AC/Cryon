package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;

/**
 * What one flag of a check is worth as evidence of cheating: how far the check is proven on real traces
 * ({@link Tier}), the magnitude at which the check gives a flag full weight, and whether a bad connection alone can
 * make it fail. Static tables, no allocation.
 */
public final class CheckProfile {

    private static final int CHECKS = CheckType.values().length;
    private static final double[] CLEAR_AT = new double[CHECKS];
    private static final boolean[] LAG_SENSITIVE = new boolean[CHECKS];
    private static final Tier[] TIER = new Tier[CHECKS];

    /**
     * How far a check has been proven on real traces. Every check not listed below is {@link #TEST}: a new check
     * starts there and moves up only once legit and cheat traces have measured it.
     */
    public enum Tier {
        /** Exact (geometry, packet order or tick count) and measured on legit and cheat traces: near proof. */
        PROOF(0.95D, 0.75D),
        /** Statistical or timing-based and measured on legit and cheat traces. */
        VALIDATED(0.80D, 0.60D),
        /** New, alert-only or with known false positives: not measured enough to trust alone. */
        TEST(0.40D, 0.35D);

        /** Highest chance one flag of such a check is real (before severity, repetition and connection). */
        public final double trust;
        /** Highest share of the player rating one family of such checks gives on its own. */
        public final double cap;

        Tier(double trust, double cap) {
            this.trust = trust;
            this.cap = cap;
        }
    }

    static {
        // The magnitude at which each check's own buffer gives a failure full weight (its FULL_WEIGHT_AT); 0 for
        // pattern and protocol checks, where the magnitude is not a distance beyond a limit.
        clear(0.25D, CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B,
                CheckType.KILLAURA_D, CheckType.BACKTRACK_E);
        clear(200.0D, CheckType.BACKTRACK_A, CheckType.BACKTRACK_B, CheckType.BACKTRACK_C, CheckType.FAKELAG_A,
                CheckType.KNOCKBACK_DELAY_A, CheckType.KNOCKBACK_DELAY_B);
        clear(2000.0D, CheckType.BLINK_A, CheckType.BLINK_B, CheckType.BADPACKETS_B);
        clear(20.0D, CheckType.FAKELAG_C, CheckType.PINGSPOOF_A);
        clear(50.0D, CheckType.BACKTRACK_G, CheckType.BACKTRACK_H);
        clear(500.0D, CheckType.FAKELAG_D);
        clear(0.2D, CheckType.VELOCITY_A, CheckType.VELOCITY_B, CheckType.VELOCITY_C, CheckType.VELOCITY_F,
                CheckType.VELOCITY_H, CheckType.VELOCITY_J, CheckType.FLY_A,
                CheckType.FLY_B, CheckType.STEP_A, CheckType.STEP_B);
        clear(5.0D, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_C);
        clear(0.1D, CheckType.KEEPSPRINT_A, CheckType.KEEPSPRINT_B);
        clear(0.05D, CheckType.NOSLOW_A, CheckType.NOSLOW_B, CheckType.SPEED_A, CheckType.SPEED_B);
        clear(45.0D, CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B);
        clear(1.0D, CheckType.FASTBREAK_A, CheckType.SCAFFOLD_C, CheckType.VELOCITY_D, CheckType.LAGSCORE_A,
                CheckType.SHIFT_A);
        clear(0.5D, CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B);
        clear(25.0D, CheckType.CRITICALS_C);
        clear(140.0D, CheckType.PINGSPOOF_C);
        clear(300.0D, CheckType.PINGSPOOF_D);
        clear(160.0D, CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F);
        clear(120.0D, CheckType.PINGSPOOF_G);
        clear(100.0D, CheckType.PINGSPOOF_H);
        // A connection that stalls or bursts can make these fail without a cheat; the rest either do not depend on
        // timing or prove the connection worked while the packets were held (BlinkB/C/D, FakeLagC, BacktrackA/C).
        lagSensitive(CheckType.TIMER_B, CheckType.TIMER_C, CheckType.BLINK_A, CheckType.FAKELAG_A, CheckType.FAKELAG_B,
                CheckType.BACKTRACK_B, CheckType.KNOCKBACK_DELAY_A, CheckType.KNOCKBACK_DELAY_B,
                CheckType.KNOCKBACK_DELAY_C, CheckType.KNOCKBACK_DELAY_D, CheckType.KNOCKBACK_DELAY_E, CheckType.VELOCITY_A, CheckType.VELOCITY_B, CheckType.VELOCITY_C, CheckType.VELOCITY_D,
                CheckType.VELOCITY_F, CheckType.VELOCITY_H, CheckType.VELOCITY_J, CheckType.BADPACKETS_B,
                CheckType.CRITICALS_C, CheckType.CRITICALS_D, CheckType.KEEPSPRINT_A, CheckType.KEEPSPRINT_B,
                // Incoming holds: a bad downlink (Wi-Fi) holds them too (legit-charli/alfa 2026-11-17).
                CheckType.BACKTRACK_A, CheckType.BACKTRACK_C, CheckType.BACKTRACK_E,
                // A ping that rises only in fights can also be a line that gets worse under load.
                CheckType.BACKTRACK_G,
                // Written milliseconds apart, but a line that loses packets holds the second of the two as well.
                CheckType.BACKTRACK_H,
                // The lag checks added up: as lag-sensitive as the checks it adds.
                CheckType.LAGSCORE_A);
        for (int i = 0; i < CHECKS; i++) {
            TIER[i] = Tier.TEST;
        }
        tier(Tier.PROOF, CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B,
                CheckType.KILLAURA_A, CheckType.KILLAURA_B, CheckType.TIMER_A, CheckType.PINGSPOOF_A,
                CheckType.PINGSPOOF_B, CheckType.BADPACKETS_A);
        tier(Tier.VALIDATED, CheckType.KILLAURA_D, CheckType.TIMER_B, CheckType.BACKTRACK_A, CheckType.BACKTRACK_B,
                CheckType.BACKTRACK_C, CheckType.FAKELAG_A, CheckType.FAKELAG_B, CheckType.FAKELAG_C,
                CheckType.BLINK_B, CheckType.BLINK_C, CheckType.BLINK_D, CheckType.BLINK_E, CheckType.BLINK_F, CheckType.BLINK_G, CheckType.VELOCITY_A, CheckType.VELOCITY_B,
                CheckType.VELOCITY_C, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_C,
                CheckType.KEEPSPRINT_A, CheckType.KEEPSPRINT_B, CheckType.KNOCKBACK_DELAY_A,
                CheckType.KNOCKBACK_DELAY_B, CheckType.FASTBREAK_A);
    }

    private static void tier(Tier tier, CheckType... types) {
        for (CheckType t : types) {
            TIER[t.ordinal()] = tier;
        }
    }

    /** How far the check is proven; {@link Tier#TEST} for anything new. */
    public static Tier tier(CheckType type) {
        return TIER[type.ordinal()];
    }

    /** Lag-sensitive checks count this much even on a stable connection: lag the server did not see may explain it. */
    static final double LAG_BASE = 0.8D;

    /**
     * Chance that one flag is real (not lag, measurement error or a check bug), 0-1: how proven the check is, how far
     * beyond the limit the flag went, whether the buffer confirmed it, and the connection at the time. Cheap, no
     * allocation.
     */
    public static double flagTrust(CheckType type, Severity severity, boolean confirmed, double linkFactor) {
        double t = tier(type).trust * severity.trust * (confirmed ? 1.0D : 0.6D)
                * Math.max(0.0D, Math.min(1.0D, linkFactor));
        return lagSensitive(type) ? t * LAG_BASE : t;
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

}
