package com.rajozost.anticheat.core.check;

import org.junit.jupiter.api.Test;

import static com.rajozost.anticheat.core.check.CombatAttribution.HITBOX;
import static com.rajozost.anticheat.core.check.CombatAttribution.HOLD;
import static com.rajozost.anticheat.core.check.CombatAttribution.MISPLACE;
import static com.rajozost.anticheat.core.check.CombatAttribution.NONE;
import static com.rajozost.anticheat.core.check.CombatAttribution.QUIET;
import static com.rajozost.anticheat.core.check.CombatAttribution.REACH;
import static com.rajozost.anticheat.core.check.CombatAttribution.REPORT;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** One cheat, one family: who owns a player's hits and what becomes of another family's failures. */
class CombatAttributionTest {

    private final CombatAttribution a = new CombatAttribution();

    @Test
    void aGrownBoxIsAsFarOutsideOnEveryFace() {
        assertEquals(NONE, a.outsidePoint(0.1, 0, true), "one point tells nothing");
        assertEquals(HITBOX, a.outsidePoint(0.1 + 2e-6, 2, true), "the same distance on another face");
    }

    @Test
    void threePointsAsFarOutsideOnOneFaceAreGrowth() {
        assertEquals(NONE, a.outsidePoint(0.03, 0, true));
        assertEquals(NONE, a.outsidePoint(0.03, 0, true));
        assertEquals(HITBOX, a.outsidePoint(0.03, 0, true));
    }

    @Test
    void aMovedBoxIsOutsideByTheMoveTimesTheCosine() {
        assertEquals(NONE, a.outsidePoint(0.131, 0, true));
        assertEquals(REACH, a.outsidePoint(0.118, 2, true));
        assertEquals(REACH, a.outsidePoint(0.124, 2, true));
    }

    @Test
    void aPointNoMoveExplainsIsGrowth() {
        assertEquals(HITBOX, a.outsidePoint(0.1, 1, false));
        assertEquals(HITBOX, a.outsidePoint(0.05, 0, true));
        assertEquals(REACH, a.outsidePoint(0.07, 0, true), "two moved points that differ show a move again");
    }

    @Test
    void untoldPointsCountAsMoved() {
        for (int i = 1; i < CombatAttribution.UNTOLD_OUTSIDE_POINTS; i++) {
            assertEquals(NONE, a.outsidePoint(0.1 + i * 5e-4, 0, true));
        }
        assertEquals(REACH, a.outsidePoint(0.1 + CombatAttribution.UNTOLD_OUTSIDE_POINTS * 5e-4, 0, true));
    }

    @Test
    void anotherFamilyIsQuietWhileTheOwnerCatches() {
        a.event();
        assertEquals(REPORT, a.verdict(CheckType.REACH_A, REACH));
        assertEquals(HOLD, a.verdict(CheckType.HITBOX_B, REACH), "the owner catches nothing yet");
        assertEquals(REPORT, a.verdict(CheckType.HITBOX_A, REACH), "a miss is never a longer ray's");
        assertEquals(REPORT, a.verdict(CheckType.BACKTRACK_E, REACH));
        a.confirmed(REACH);
        assertEquals(QUIET, a.verdict(CheckType.HITBOX_B, REACH));
        assertEquals(QUIET, a.verdict(CheckType.MISPLACE_B, REACH));
        for (int i = 0; i <= CombatAttribution.CATCHING_EVENTS; i++) {
            a.event();
        }
        assertEquals(HOLD, a.verdict(CheckType.MISPLACE_B, REACH), "the owner stopped catching");
        a.hitPoint(MISPLACE, false);
        assertEquals(MISPLACE, a.attackOwner(true), "a hit point outranks attacks");
    }
}
