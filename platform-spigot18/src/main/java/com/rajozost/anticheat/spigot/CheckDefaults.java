package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.EnumSet;
import java.util.Set;

/**
 * What a confirmed violation of each rule does unless config.yml says otherwise. A new rule only alerts and logs: it is
 * added here once legit play has measured it ({@code docs/checks}).
 */
final class CheckDefaults {

    /** Counts towards an auto-ban. */
    private static final Set<CheckType> BANS = EnumSet.of(
            CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B, CheckType.KILLAURA_A,
            CheckType.KILLAURA_D, CheckType.WALL_A, CheckType.WALL_B, CheckType.WALL_C, CheckType.TIMER_A,
            CheckType.TIMER_B,
            CheckType.BACKTRACK_A, CheckType.BACKTRACK_B, CheckType.BACKTRACK_C, CheckType.FAKELAG_A,
            CheckType.BLINK_B, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_C,
            CheckType.AUTOCLICKER_D, CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H,
            CheckType.AUTOCLICKER_I, CheckType.AUTOCLICKER_J, CheckType.INVENTORY_WALK_A, CheckType.CRITICALS_A,
            CheckType.CRITICALS_B, CheckType.CRITICALS_C, CheckType.CRITICALS_D, CheckType.KNOCKBACK_DELAY_B,
            CheckType.FASTBREAK_A, CheckType.FASTPLACE_B, CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B,
            CheckType.BADPACKETS_A, CheckType.BADPACKETS_B, CheckType.AUTOTOOL_A);

    /** Sets back, cancels hits or drops the packet ({@link Punishments#kind}). */
    private static final Set<CheckType> MITIGATES = EnumSet.of(
            CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B, CheckType.KILLAURA_A,
            CheckType.KILLAURA_D, CheckType.KILLAURA_E, CheckType.WALL_A, CheckType.WALL_B, CheckType.WALL_C,
            CheckType.TIMER_A,
            CheckType.TIMER_B, CheckType.BACKTRACK_A, CheckType.BACKTRACK_B, CheckType.BACKTRACK_C,
            CheckType.FAKELAG_A, CheckType.FAKELAG_C, CheckType.BLINK_B, CheckType.BLINK_D, CheckType.BLINK_E,
            CheckType.BLINK_F, CheckType.BLINK_G, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B,
            CheckType.AUTOCLICKER_C, CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H,
            CheckType.AUTOCLICKER_I, CheckType.INVENTORY_WALK_A, CheckType.INVENTORY_WALK_B,
            CheckType.INVENTORY_WALK_C, CheckType.CRITICALS_A, CheckType.CRITICALS_B, CheckType.CRITICALS_C,
            CheckType.CRITICALS_D, CheckType.KNOCKBACK_DELAY_B, CheckType.KNOCKBACK_DISPLACE_C,
            CheckType.FASTBREAK_A, CheckType.FASTPLACE_A, CheckType.FASTPLACE_B, CheckType.FASTPLACE_C,
            CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C, CheckType.SCAFFOLD_D,
            CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_F, CheckType.INTERACT_A, CheckType.INTERACT_B,
            CheckType.INTERACT_C, CheckType.INTERACT_D, CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B,
            CheckType.PINGSPOOF_C, CheckType.BADPACKETS_A, CheckType.BADPACKETS_B, CheckType.BADPACKETS_C,
            CheckType.BADPACKETS_D, CheckType.BADPACKETS_E, CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C,
            CheckType.PHASE_D, CheckType.BADPACKETS_F, CheckType.AUTOFISH_A, CheckType.PREDICTION_A,
            CheckType.BADPACKETS_G, CheckType.BADPACKETS_H, CheckType.KILLAURA_G, CheckType.KILLAURA_I,
            CheckType.KILLAURA_J, CheckType.KILLAURA_M, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J,
            CheckType.BADPACKETS_K, CheckType.CRASHER_A, CheckType.CRASHER_B, CheckType.CRASHER_C,
            CheckType.CRASHER_D, CheckType.CRASHER_E);

    private CheckDefaults() {
    }

    static boolean mitigates(CheckType type) {
        return MITIGATES.contains(type);
    }

    static boolean bans(CheckType type) {
        return BANS.contains(type);
    }
}
