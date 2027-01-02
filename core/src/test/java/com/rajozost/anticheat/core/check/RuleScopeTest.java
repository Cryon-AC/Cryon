package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RuleScopeTest {

    @Test
    void a188ServerWithoutOtherVersionsHasNoUseForNewerRules() {
        Set<CheckType> used = RuleScope.of(Protocols.V1_8, false);
        for (CheckType type : EnumSet.of(CheckType.CRYSTALAURA_A, CheckType.ANCHORAURA_A, CheckType.AUTOTOTEM_A,
                CheckType.JUMP_A, CheckType.JUMP_B, CheckType.VEHICLE_A, CheckType.XRAY_A, CheckType.TRIGGERBOT_B,
                CheckType.KILLAURA_Q, CheckType.KILLAURA_R, CheckType.AIM_R, CheckType.BADPACKETS_Z)) {
            assertFalse(used.contains(type), type.id());
        }
        for (CheckType type : EnumSet.of(CheckType.REACH_A, CheckType.TRIGGERBOT_A, CheckType.TRIGGERBOT_C,
                CheckType.PREDICTION_A, CheckType.AUTOBLOCK_A, CheckType.REFILL_D, CheckType.CRASHER_A,
                CheckType.CLIENT_A)) {
            assertTrue(used.contains(type), type.id());
        }
    }

    /** Newer clients bring the rules that read their keys, but no crystals to a 1.8.8 server. */
    @Test
    void otherVersionsOnlyEverAddRules() {
        Set<CheckType> with = RuleScope.of(Protocols.V1_8, true);
        assertTrue(with.containsAll(RuleScope.of(Protocols.V1_8, false)));
        assertTrue(with.contains(CheckType.JUMP_A));
        assertFalse(with.contains(CheckType.CRYSTALAURA_A));
        assertTrue(RuleScope.of(Protocols.V1_21_11, true).containsAll(RuleScope.of(Protocols.V1_21_11, false)));
    }

    @Test
    void aModernServerHidesWhatOnlyOldClientsFail() {
        Set<CheckType> used = RuleScope.of(Protocols.V1_21_11, false);
        assertTrue(used.containsAll(EnumSet.of(CheckType.CRYSTALAURA_A, CheckType.ANCHORAURA_B, CheckType.TRIGGERBOT_B,
                CheckType.REACH_A, CheckType.PREDICTION_A, CheckType.VEHICLE_A)));
        assertFalse(used.contains(CheckType.AUTOBLOCK_A));
        assertFalse(used.contains(CheckType.BLOCKHIT_A));
        assertTrue(RuleScope.of(Protocols.V1_21_11, true).contains(CheckType.AUTOBLOCK_A));
    }

    /** Every rule is of use somewhere: one that is registered nowhere is a mistake. */
    @Test
    void everythingJudgesSomewhere() {
        Set<CheckType> all = EnumSet.copyOf(RuleScope.of(Protocols.V1_8, true));
        all.addAll(RuleScope.of(Protocols.V1_21_11, true));
        assertEquals(EnumSet.allOf(CheckType.class), all);
    }
}
