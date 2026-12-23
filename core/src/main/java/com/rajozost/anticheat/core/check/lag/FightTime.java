package com.rajozost.anticheat.core.check.lag;

/** How long the player fought and did not, decayed: what the rates of {@link HoldRate} are per second of. */
final class FightTime {

    /** Time constant of the player's hold baseline. */
    static final int BASELINE_TAU_SECONDS = 120;
    /** An attack this long ago or less is a fight. */
    static final long COMBAT_LEAD_NANOS = 1_000_000_000L;

    double combatSeconds;
    double calmSeconds;

    /** What a baseline keeps after {@code gap}. */
    static double keep(long gap) {
        return Math.exp(-seconds(gap) / (double) BASELINE_TAU_SECONDS);
    }

    static double seconds(long gap) {
        return Math.min(gap, 1_000_000_000L) / 1e9;
    }

    void decay(double keep) {
        combatSeconds *= keep;
        calmSeconds *= keep;
    }

    void add(double seconds, boolean fighting) {
        if (fighting) {
            combatSeconds += seconds;
        } else {
            calmSeconds += seconds;
        }
    }
}
