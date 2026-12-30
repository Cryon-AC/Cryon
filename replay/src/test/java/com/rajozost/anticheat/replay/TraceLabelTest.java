package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the simulator makes of a new flag, by the trace's label and expected column. */
class TraceLabelTest {

    /** The problems of a trace whose baseline has one AimP, and which now has two and one of {@code id}. */
    private static List<String> problems(String label, String expected, String id) {
        SimulatorTest.Result r = new SimulatorTest.Result("t", label, expected, "-", false);
        r.counts.put(id, 1);
        r.counts.put("AimP", 2);
        TreeMap<String, Integer> base = new TreeMap<>();
        base.put("AimP", 1);
        List<String> out = new ArrayList<>();
        SimulatorTest.judge(r, base, out);
        return out;
    }

    @Test
    void anotherFamilysFlagIsFalseWhereOneCheatWasOn() {
        assertEquals(1, problems("cheat", "AimP,~Aim", "ReachB").size());
        assertEquals(1, problems("cheat", "AimP,~Aim", "KillAuraD").size());
        assertTrue(problems("cheat", "AimP,~Aim", "AimM").isEmpty());
    }

    @Test
    void anyFlagIsRightWhereMoreMayHaveBeenOn() {
        assertTrue(problems("cheat", "AimP", "ReachB").isEmpty());
        assertEquals(2, problems("pending", "-", "ReachB").size());
        assertEquals(1, problems("legit", "~Aim", "ReachB").size());
    }

    @Test
    void theOnlyCheatMayBeConfirmedByItsOwnFamilyAlone() {
        assertTrue(CorpusTest.cheatFor("cheat", "AimP,~Aim", CheckType.AIM_H));
        assertFalse(CorpusTest.cheatFor("cheat", "AimP,~Aim", CheckType.REACH_B));
        assertTrue(CorpusTest.cheatFor("cheat", "AimP", CheckType.REACH_B));
        assertFalse(CorpusTest.cheatFor("legit", "-", CheckType.AIM_P));
    }
}
