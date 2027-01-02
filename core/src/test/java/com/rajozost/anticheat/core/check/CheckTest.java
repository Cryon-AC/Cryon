package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CheckTest {

    @Test
    void everyRuleBelongsToExactlyOneCheck() {
        EnumSet<CheckType> seen = EnumSet.noneOf(CheckType.class);
        for (Check check : Check.values()) {
            assertFalse(check.rules().isEmpty(), check.label());
            for (CheckType rule : check.rules()) {
                assertTrue(seen.add(rule), rule.id() + " is in two checks");
                assertSame(check, Check.of(rule));
            }
        }
        assertEquals(EnumSet.allOf(CheckType.class), seen);
        assertEquals(23, Check.values().length);
    }

    @Test
    void rulesHaveUniqueNames() {
        Set<String> labels = new HashSet<>();
        for (CheckType rule : CheckType.values()) {
            assertTrue(labels.add(Check.label(rule)), Check.label(rule));
            assertSame(rule, Check.parseRule(Check.label(rule)));
            assertSame(rule, Check.parseRule(rule.id()));
        }
    }

    @Test
    void aRuleFromAnotherFamilyKeepsItsName() {
        assertEquals("Reach (A)", Check.label(CheckType.REACH_A));
        assertEquals("Reach (MisplaceA)", Check.label(CheckType.MISPLACE_A));
        assertEquals("Backtrack (BlinkG)", Check.label(CheckType.BLINK_G));
        assertSame(Check.KILLAURA, Check.of(CheckType.KILLAURA_A));
        assertSame(Check.HITTIMING, Check.of(CheckType.WTAP_B));
        assertSame(Check.HITTIMING, Check.of(CheckType.WTAP_A));
        assertSame(Check.BACKTRACK, Check.of(CheckType.BLINK_G));
        assertSame(Check.PINGSPOOF, Check.of(CheckType.BADPACKETS_B));
        assertSame(Check.BADPACKETS, Check.of(CheckType.VEHICLE_C));
        assertSame(Check.MOVEMENT, Check.of(CheckType.VEHICLE_A));
    }

    /** Rules that judge a pattern or timing and are not proven on real traces: no cancelled hit, setback or ban. */
    @Test
    void unprovenStatisticalRulesOnlyFlag() {
        for (CheckType rule : EnumSet.of(CheckType.KILLAURA_D, CheckType.KILLAURA_G, CheckType.TRIGGERBOT_A,
                CheckType.KILLAURA_M, CheckType.INVENTORY_WALK_A, CheckType.CRITICALS_C, CheckType.CRITICALS_D,
                CheckType.BADPACKETS_B, CheckType.BACKTRACK_H, CheckType.BLINK_G, CheckType.BLINK_H,
                CheckType.PINGSPOOF_C, CheckType.AUTOCLICKER_C, CheckType.AUTOCLICKER_G)) {
            assertFalse(rule.rule().mitigates, rule.id());
            assertFalse(rule.rule().bans, rule.id());
            assertEquals(0.0D, rule.rule().banWeight, rule.id());
            assertTrue(rule.rule().settings.alerts, rule.id());
        }
    }

    @Test
    void lookups() {
        assertSame(Check.AIM, Check.byName("aim"));
        assertNull(Check.byName("ReachA"));
        assertSame(CheckType.REACH_A, Check.parseRule("reach(a)"));
        assertNull(Check.parseRule("Reach"));
        assertEquals("Reach (A)", Check.labelOf("ReachA"));
        assertEquals("AimA", Check.labelOf("AimA"));
    }

    /** A rule that changed family is found by its former ID too, and no new rule takes that ID. */
    @Test
    void aFormerIdFindsItsRule() {
        assertSame(Check.TRIGGERBOT, Check.of(CheckType.TRIGGERBOT_A));
        assertSame(CheckType.TRIGGERBOT_A, CheckType.byId("KillAuraI"));
        assertSame(CheckType.TRIGGERBOT_B, Check.parseRule("KillAura (O)"));
        assertEquals("TriggerBot (B)", Check.labelOf("KillAuraO"));
        for (CheckType rule : CheckType.values()) {
            assertFalse(RenamedRules.FORMER.containsKey(rule.id()), rule.id());
        }
    }
}
