package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;

/**
 * What one flag of a check is worth as evidence of cheating: how far the check is proven on real traces
 * ({@link Tier}), the magnitude at which the check gives a flag full weight, and whether a bad connection alone can
 * make it fail. The values stand with each rule ({@link CheckType}).
 */
public final class CheckProfile {

    /**
     * How far a check has been proven on real traces. A new check starts as {@link #TEST} and moves up
     * only once legit and cheat traces have measured it.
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

    /** How far the check is proven; {@link Tier#TEST} for anything new. */
    public static Tier tier(CheckType type) {
        return type.rule().tier;
    }

    /** Lag-sensitive checks count this much even on a stable connection: lag the server did not see may explain it. */
    static final double LAG_BASE = 0.8D;

    /**
     * Chance that one flag is real (not lag, measurement error or a check bug), 0-1: how proven the check is, how far
     * beyond the limit the flag went, whether the buffer confirmed it, and the connection at the time. 0 for ClientE
     * and InventoryWalkE: a version and a key setting say nothing about cheating. Cheap, no allocation.
     */
    public static double flagTrust(CheckType type, Severity severity, boolean confirmed, double linkFactor) {
        if (type == CheckType.CLIENT_E || type == CheckType.INVENTORY_WALK_E) {
            return 0.0D;
        }
        double t = tier(type).trust * severity.trust * (confirmed ? 1.0D : 0.6D)
                * Math.max(0.0D, Math.min(1.0D, linkFactor));
        return lagSensitive(type) ? t * LAG_BASE : t;
    }

    /**
     * Whether the check judges a hit by where the client showed the target. Reach, Hitbox and Misplace all do, so one
     * wrong target position fails all three: together they are one proof, never several ({@code FaultInjectionTest}).
     */
    public static boolean judgesTargetPosition(CheckType type) {
        String family = type.family();
        return family.equals("Reach") || family.equals("Hitbox") || family.equals("Misplace");
    }

    private CheckProfile() {
    }

    /** Magnitude of a clear (full-weight) failure, or 0 for a pattern/protocol check. */
    public static double clearAt(CheckType type) {
        return type.rule().clearAt;
    }

    /** True if lag or packet loss alone can make this check fail. */
    public static boolean lagSensitive(CheckType type) {
        return type.rule().lagSensitive;
    }
}
