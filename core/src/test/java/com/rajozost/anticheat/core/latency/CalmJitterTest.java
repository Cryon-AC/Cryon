package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CalmJitterTest {

    private static final long MS = 1_000_000L;
    private static final long S = 1_000_000_000L;

    @Test
    void noAllowanceWithoutEnoughCalmSeconds() {
        CalmJitter j = new CalmJitter();
        for (int s = 0; s < CalmJitter.MIN_CALM_SECONDS - 1; s++) {
            j.onAnswer(300 * MS, s * S);
        }
        assertEquals(-1, j.allowanceNanos(9 * S, 20 * MS));
    }

    @Test
    void secondSlowestCalmAnswerAboveTheFloor() {
        CalmJitter j = new CalmJitter();
        for (int s = 0; s < 20; s++) {
            j.onAnswer((s == 5 ? 900 : s == 7 ? 120 : 30) * MS, s * S + 1);
        }
        // One outage (900 ms) does not open the window; the second slowest (120 ms) does.
        assertEquals(100 * MS, j.allowanceNanos(20 * S, 20 * MS));
    }

    @Test
    void answersWhileFightingAndOldSecondsDoNotCount() {
        CalmJitter j = new CalmJitter();
        for (int s = 0; s < 20; s++) {
            j.onAnswer(40 * MS, s * S);
        }
        j.onAttack(20 * S);
        for (int s = 20; s < 30; s++) {
            j.onAnswer(400 * MS, s * S + 1); // fighting: a Backtrack's holds
            j.onAttack(s * S + 2);
        }
        assertEquals(20 * MS, j.allowanceNanos(30 * S, 20 * MS));
        // A minute later every calm second has left the window.
        assertEquals(-1, j.allowanceNanos(100 * S, 20 * MS));
    }
}
