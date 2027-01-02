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
            for (CheckType rule : check.signs()) {
                assertTrue(seen.add(rule), rule.id() + " is in two checks");
                assertSame(check, Check.of(rule));
            }
        }
        assertEquals(EnumSet.allOf(CheckType.class), seen);
        assertEquals(25, Check.values().length);
    }

    @Test
    void rulesHaveUniqueNames() {
        Set<String> labels = new HashSet<>();
        for (CheckType rule : RuleGroups.leadsFirst()) {
            assertEquals(RuleGroups.isLead(rule), labels.add(Check.label(rule)), Check.label(rule));
            assertSame(RuleGroups.lead(rule), Check.parseRule(Check.label(rule)));
            assertSame(rule, Check.parseRule(rule.id()));
        }
    }

    /** The signs of one rule share its name, switch and check, and keep their own ID. */
    @Test
    void signsOfTheSameCheatAreOneRule() {
        assertSame(CheckType.WALL_A, RuleGroups.lead(CheckType.WALL_C));
        assertEquals("Wall (A)", Check.label(CheckType.WALL_C));
        assertEquals("C", Check.key(CheckType.WALL_C));
        assertSame(CheckType.WALL_C, Check.parseRule("Wall (C)"));
        assertEquals(java.util.Arrays.asList(CheckType.WALL_A, CheckType.WALL_B), Check.WALL.rules());
        assertEquals(5, Check.WALL.signs().size());
        int rules = 0;
        for (Check check : Check.values()) {
            rules += check.rules().size();
        }
        assertEquals(RuleGroups.leads().size(), rules);
        assertEquals(CheckType.values().length, new HashSet<>(RuleGroups.leadsFirst()).size());
    }

    @Test
    void aRuleFromAnotherFamilyKeepsItsName() {
        assertEquals("Reach (A)", Check.label(CheckType.REACH_A));
        assertEquals("AutoBlock (BlockHitA)", Check.label(CheckType.BLOCKHIT_A));
        assertEquals("MisplaceA", Check.key(CheckType.MISPLACE_A));
        assertEquals("Reach (D)", Check.label(CheckType.MISPLACE_A));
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
        assertSame(CheckType.AUTOBLOCK_C, CheckType.byId("KillAuraE"));
        assertSame(Check.AUTOBLOCK, Check.of(CheckType.BLOCKHIT_A));
        assertSame(Check.CRYSTAL, Check.of(CheckType.AUTOTOTEM_A));
        assertSame(CheckType.TRIGGERBOT_C, Check.parseRule("KillAura (P)"));
        assertEquals("TriggerBot (B)", Check.labelOf("KillAuraO"));
        for (CheckType rule : CheckType.values()) {
            assertFalse(RenamedRules.FORMER.containsKey(rule.id()), rule.id());
        }
    }
}
