package com.rajozost.anticheat.core.punish;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SuspectWindowTest {

    private static final long WINDOW = TimeUnit.SECONDS.toNanos(180);
    /** System.nanoTime may be negative. */
    private static final long START = -TimeUnit.SECONDS.toNanos(50);

    private final SuspectWindow window = new SuspectWindow();

    private boolean suspect(long now) {
        return window.suspect(now, WINDOW, 2);
    }

    @Test
    void nobodyIsASuspectWithoutFlags() {
        assertFalse(suspect(START));
        assertFalse(suspect(0L));
    }

    @Test
    void oneWrongCheckIsNeverEnough() {
        for (int i = 0; i < 1000; i++) {
            window.confirmed(CheckType.KILLAURA_A, START + i);
        }
        assertFalse(suspect(START + 1000));
    }

    @Test
    void checksThatFailForOneReasonCountOnce() {
        CheckType[][] together = {
                {CheckType.REACH_A, CheckType.HITBOX_A, CheckType.MISPLACE_A},
                {CheckType.TIMER_A, CheckType.TIMER_B, CheckType.BACKTRACK_E, CheckType.BLINK_B, CheckType.FAKELAG_C,
                        CheckType.PINGSPOOF_C, CheckType.BLINK_G},
                {CheckType.PREDICTION_A, CheckType.PHASE_A, CheckType.INVENTORY_WALK_A},
        };
        for (CheckType[] rules : together) {
            SuspectWindow one = new SuspectWindow();
            for (CheckType rule : rules) {
                assertTrue(SuspectWindow.sameCause(rules[0], rule), rule.id());
                one.confirmed(rule, START);
            }
            assertFalse(one.suspect(START, WINDOW, 2), rules[0].id());
        }
    }

    /** What the player joined with, and packet floods, are no sign of cheating in a fight. */
    @Test
    void theClientItselfCountsForNothing() {
        window.confirmed(CheckType.CLIENT_A, START);
        window.confirmed(CheckType.CRASHER_A, START);
        assertFalse(window.suspect(START, WINDOW, 1));
    }

    @Test
    void twoIndependentChecksMakeASuspectUntilOneIsOld() {
        window.confirmed(CheckType.KILLAURA_A, START);
        window.confirmed(CheckType.REACH_A, START + WINDOW / 2);
        assertTrue(suspect(START + WINDOW - 1));
        assertFalse(suspect(START + WINDOW));
        window.confirmed(CheckType.KILLAURA_A, START + WINDOW);
        assertTrue(suspect(START + WINDOW));
    }
}
