package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VersionHoldTest {

    private static Violation v(CheckType type) {
        return new Violation(type, UUID.randomUUID(), "p", 1, false, 1.0D, 0.1D, "x", -1L);
    }

    @Test
    void settledJudgesEverythingAtOnce() {
        VersionHold hold = new VersionHold();
        assertTrue(hold.admit(v(CheckType.REACH_A)));
        assertTrue(hold.settle(true).isEmpty());
    }

    @Test
    void pendingHoldsInOrderAndHandsBackWhenJudged() {
        VersionHold hold = new VersionHold();
        hold.hold();
        Violation a = v(CheckType.TIMER_A);
        Violation b = v(CheckType.CLIENT_G);
        assertFalse(hold.admit(a));
        assertFalse(hold.admit(b), "the settings of a client the proxy has not named yet may be Via's");
        assertTrue(hold.pending());
        List<Violation> back = hold.settle(true);
        assertEquals(2, back.size());
        assertEquals(a, back.get(0));
        assertEquals(b, back.get(1));
        assertFalse(hold.pending());
        assertTrue(hold.admit(v(CheckType.REACH_A)));
    }

    @Test
    void heldViolationsAreBounded() {
        VersionHold hold = new VersionHold();
        hold.hold();
        for (int i = 0; i < 1000; i++) {
            hold.admit(v(CheckType.PREDICTION_A));
        }
        assertEquals(VersionHold.MAX_HELD, hold.settle(true).size());
    }

    @Test
    void aClientTheServerCannotJudgeKeepsOnlyVersionFreeFacts() {
        VersionHold hold = new VersionHold();
        hold.hold();
        hold.admit(v(CheckType.TIMER_A));
        hold.admit(v(CheckType.CLIENT_B));
        hold.admit(v(CheckType.CLIENT_G));
        hold.admit(v(CheckType.CLIENT_A));
        List<Violation> back = hold.settle(false);
        assertEquals(2, back.size());
        assertEquals(CheckType.CLIENT_B, back.get(0).check);
        assertEquals(CheckType.CLIENT_A, back.get(1).check);
        assertTrue(hold.misjudged());
        // Its 1.8 checks keep running but do not count; the Client checks (ClientE names the version) do, and so do
        // the families whose version branches follow the release by themselves (PredictionA from #212).
        assertFalse(hold.admit(v(CheckType.REACH_A)));
        assertTrue(hold.admit(v(CheckType.PREDICTION_A)));
        // The movement families too, but not NoSlowA (a 1.9+ client gets it nowhere) and KeepSprint, which needs the
        // attack speed ViaVersion writes on the proxy.
        assertTrue(hold.admit(v(CheckType.SPRINT_A)));
        assertTrue(hold.admit(v(CheckType.SPEED_A)));
        assertTrue(hold.admit(v(CheckType.PHASE_A)));
        assertTrue(hold.admit(v(CheckType.CRITICALS_A)));
        assertFalse(hold.admit(v(CheckType.NOSLOW_A)));
        assertFalse(hold.admit(v(CheckType.KEEPSPRINT_A)));
        // LateViaCombat has instances of its own for these.
        assertFalse(hold.admit(v(CheckType.KILLAURA_F)));
        assertFalse(hold.admit(v(CheckType.AUTOCLICKER_A)));
        assertTrue(hold.admit(v(CheckType.KILLAURA_L)));
        assertTrue(hold.admit(v(CheckType.CRASHER_A)));
        assertTrue(hold.admit(v(CheckType.CLIENT_E)));
        // Scaffold, Tower and FastPlace from #303.
        assertTrue(hold.admit(v(CheckType.SCAFFOLD_B)));
        assertTrue(hold.admit(v(CheckType.TOWER_A)));
        assertTrue(hold.admit(v(CheckType.FASTPLACE_B)));
        // Interact, FastBreak, AutoTool and Nuker too, and Wall.
        assertTrue(hold.admit(v(CheckType.INTERACT_B)));
        assertTrue(hold.admit(v(CheckType.FASTBREAK_A)));
        assertTrue(hold.admit(v(CheckType.AUTOTOOL_A)));
        assertTrue(hold.admit(v(CheckType.NUKER_A)));
        assertTrue(hold.admit(v(CheckType.WALL_A)));
        // The lag families too, but BacktrackE: the 1.8 CombatChecks judge it there (LateViaCombat has its own).
        assertTrue(hold.admit(v(CheckType.BACKTRACK_F)));
        assertTrue(hold.admit(v(CheckType.BLINK_B)));
        assertTrue(hold.admit(v(CheckType.PINGSPOOF_A)));
        assertTrue(hold.admit(v(CheckType.KNOCKBACK_DELAY_D)));
        assertTrue(hold.admit(v(CheckType.LAGSCORE_A)));
        assertTrue(hold.admit(v(CheckType.KNOCKBACK_DISPLACE_C)));
        assertFalse(hold.admit(v(CheckType.BACKTRACK_E)));
    }
}
