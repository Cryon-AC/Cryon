package com.rajozost.anticheat.core.check;

import static com.rajozost.anticheat.core.check.CheckType.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Which {@link CheckType}s are signs of the same cheat. An owner sees one rule, named after the first of them (its
 * lead): one switch, one alert name, one count. Each sign still judges on its own, with its own buffer, threshold and
 * ID in traces, telemetry and the player history, because they rest on different evidence.
 *
 * <p>A new sign of a cheat that already has a rule is added to that rule's line here; only a cheat no rule covers gets
 * a rule of its own.
 */
public final class RuleGroups {

    /** Lead first, then its further signs. A type that is not here is a rule by itself. */
    private static final CheckType[][] GROUPS = {
            {REACH_A, REACH_B, MISPLACE_B},
            {REACH_D, MISPLACE_A},
            {ANTIFIREBALL_A, ANTIFIREBALL_B},
            {HITBOX_A, HITBOX_B},
            {KNOCKBACK_DISPLACE_C, KNOCKBACK_DISPLACE_D},
            {AUTOTOOL_B, AUTOTOOL_C},
            {AUTOBLOCK_A, AUTOBLOCK_B},
            {CRYSTALAURA_A, CRYSTALAURA_B},
            {ANCHORAURA_A, ANCHORAURA_B},
            {AUTOTOTEM_A, AUTOTOTEM_B, AUTOTOTEM_C},
            {AIM_H, AIM_M},
            {WALL_A, WALL_C, WALL_D},
            {WALL_B, WALL_E},
            {AUTOCLICKER_A, AUTOCLICKER_C},
            {AUTOCLICKER_D, AUTOCLICKER_I},
            {AUTOCLICKER_E, AUTOCLICKER_G, AUTOCLICKER_H, AUTOCLICKER_J},
            {VELOCITY_E, VELOCITY_I},
            {KNOCKBACK_DELAY_B, KNOCKBACK_DELAY_C, KNOCKBACK_DELAY_D, KNOCKBACK_DELAY_E},
            {WTAP_A, WTAP_D, WTAP_E, WTAP_F},
            {HITSELECT_A, HITSELECT_C},
            {VEHICLE_A, VEHICLE_B},
            {PHASE_A, PHASE_B, PHASE_C, PHASE_D},
            {INVENTORY_WALK_A, INVENTORY_WALK_C, INVENTORY_WALK_D, INVENTORY_WALK_E},
            {TICKBASE_A, TICKBASE_B},
            {BACKTRACK_A, BACKTRACK_B, BACKTRACK_C, BACKTRACK_I, BACKTRACK_J},
            {BACKTRACK_H, BLINK_G},
            {BLINK_D, BLINK_E, BLINK_F},
            {FAKELAG_A, FAKELAG_D, FAKELAG_E},
            {PINGSPOOF_C, PINGSPOOF_E, PINGSPOOF_F},
            {PINGSPOOF_D, PINGSPOOF_G, PINGSPOOF_H},
            {SCAFFOLD_A, SCAFFOLD_B},
            {SCAFFOLD_D, SCAFFOLD_I},
            {FASTPLACE_A, FASTPLACE_C},
            {INTERACT_A, INTERACT_B},
            {INTERACT_D, INTERACT_E},
            {AUTOMINE_B, AUTOMINE_C, AUTOMINE_D, AUTOMINE_E},
            {CHESTSTEALER_C, CHESTSTEALER_B},
            {CHESTSTEALER_D, CHESTSTEALER_E},
            {REFILL_C, REFILL_D, REFILL_E},
            {AUTOPOT_B, AUTOPOT_D},
    };

    private static final CheckType[] LEAD = CheckType.values();
    private static final List<List<CheckType>> OTHERS = new ArrayList<>();
    private static final List<CheckType> LEADS;
    private static final List<CheckType> LEADS_FIRST;

    static {
        for (int i = 0; i < LEAD.length; i++) {
            OTHERS.add(Collections.emptyList());
        }
        for (CheckType[] group : GROUPS) {
            List<CheckType> others = Arrays.asList(group).subList(1, group.length);
            OTHERS.set(group[0].ordinal(), Collections.unmodifiableList(others));
            for (CheckType sign : others) {
                if (LEAD[sign.ordinal()] != sign) {
                    throw new IllegalStateException(sign.id() + " is in two groups");
                }
                LEAD[sign.ordinal()] = group[0];
            }
        }
        List<CheckType> order = new ArrayList<>();
        for (CheckType type : CheckType.values()) {
            if (isLead(type)) {
                order.add(type);
            }
        }
        LEADS = Collections.unmodifiableList(new ArrayList<>(order));
        for (CheckType type : CheckType.values()) {
            if (!isLead(type)) {
                order.add(type);
            }
        }
        LEADS_FIRST = Collections.unmodifiableList(order);
    }

    private RuleGroups() {
    }

    /** The rule an owner sees for {@code type}; most types are their own. No allocation. */
    public static CheckType lead(CheckType type) {
        return LEAD[type.ordinal()];
    }

    public static boolean isLead(CheckType type) {
        return LEAD[type.ordinal()] == type;
    }

    /** The further signs of a rule; empty for most, and for a sign itself. */
    public static List<CheckType> others(CheckType lead) {
        return OTHERS.get(lead.ordinal());
    }

    /** Every rule an owner sees. */
    public static List<CheckType> leads() {
        return LEADS;
    }

    /** Every type, each rule before its further signs: the order to write settings in, as a sign follows its rule. */
    public static List<CheckType> leadsFirst() {
        return LEADS_FIRST;
    }
}
