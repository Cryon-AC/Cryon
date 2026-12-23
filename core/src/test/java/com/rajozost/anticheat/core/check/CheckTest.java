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
        assertEquals(24, Check.values().length);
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
        assertEquals("Aim (KillAuraD)", Check.label(CheckType.KILLAURA_D));
        assertSame(Check.KILLAURA, Check.of(CheckType.KILLAURA_A));
        assertSame(Check.KEEPSPRINT, Check.of(CheckType.WTAP_B));
        assertSame(Check.HITTIMING, Check.of(CheckType.WTAP_A));
        assertSame(Check.BACKTRACK, Check.of(CheckType.BLINK_G));
        assertSame(Check.PINGSPOOF, Check.of(CheckType.BADPACKETS_B));
        assertSame(Check.BADPACKETS, Check.of(CheckType.VEHICLE_C));
        assertSame(Check.MOVEMENT, Check.of(CheckType.VEHICLE_A));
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
}
