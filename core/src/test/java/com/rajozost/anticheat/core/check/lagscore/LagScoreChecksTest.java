package com.rajozost.anticheat.core.check.lagscore;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LagScoreChecksTest {

    private static final long S = 1_000_000_000L;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final List<Violation> out = new ArrayList<>();
    private final LagScoreChecks score = new LagScoreChecks(CheckConfig::defaults, out::add, ctx);

    private void at(long seconds) {
        score.onClientTick(ctx, seconds * S);
    }

    private void fail(CheckType t, double buffer) {
        score.onViolation(new Violation(t, ctx.uuid(), ctx.name(), 1, false, buffer, 1.0D, "x", -1));
    }

    @Test
    void oneCheckAloneNeverFails() {
        for (int i = 0; i < 20; i++) {
            at(10 + i * 6L);
            fail(CheckType.BACKTRACK_A, 5.0D);
        }
        assertEquals(0, score.failures());
        assertTrue(out.isEmpty());
    }

    @Test
    void twoChecksBelowTheirThresholdsAddUp() {
        at(10);
        fail(CheckType.FAKELAG_B, 1.5D); // 0.6
        assertEquals(0, score.failures());
        at(20);
        fail(CheckType.BACKTRACK_E, 1.5D); // 0.6 + 0.6 * 2^(-10/60) = 1.13
        assertEquals(1, score.failures());
        assertFalse(out.get(0).confirmed);
        assertEquals(CheckType.LAGSCORE_A, out.get(0).check);
        at(30);
        fail(CheckType.PINGSPOOF_G, 1.5D);
        assertEquals(2, score.failures());
        assertTrue(out.get(1).confirmed);
    }

    @Test
    void weakOrOldSignalsDoNotCount() {
        at(10);
        fail(CheckType.FAKELAG_B, 1.5D);
        at(200); // 0.6 halved three times: 0.06 < 0.25
        fail(CheckType.BACKTRACK_E, 2.4D);
        assertEquals(0, score.failures());
        at(205);
        fail(CheckType.BLINK_A, 0.5D); // 0.2 < 0.25
        assertEquals(0, score.failures());
    }

    @Test
    void atMostOneFailureEveryFiveSeconds() {
        at(10);
        fail(CheckType.FAKELAG_B, 2.0D);
        fail(CheckType.BACKTRACK_E, 2.0D);
        fail(CheckType.BACKTRACK_A, 2.0D);
        at(12);
        fail(CheckType.BACKTRACK_A, 2.0D);
        assertEquals(1, score.failures());
        at(16);
        fail(CheckType.BACKTRACK_A, 2.0D);
        assertEquals(2, score.failures());
    }

    @Test
    void ignoresOtherChecksAndItself() {
        at(10);
        fail(CheckType.REACH_A, 2.4D);
        fail(CheckType.TIMER_A, 2.4D);
        fail(CheckType.LAGSCORE_A, 2.4D);
        fail(CheckType.BACKTRACK_A, 2.4D);
        assertEquals(0, score.failures());
        assertFalse(LagScoreChecks.counts(CheckType.LAGSCORE_A));
        assertTrue(LagScoreChecks.counts(CheckType.PINGSPOOF_G));
    }
    @Test
    void violationsBeforeFirstTickDoNotSeedEvidence() {
        fail(CheckType.BACKTRACK_A, 100.0D);
        at(10);
        fail(CheckType.FAKELAG_B, 100.0D);
        assertEquals(0, score.failures());
    }

    @Test
    void cooldownAllowsExactlyFiveSecondsAndLevelsAreCapped() {
        at(10);
        fail(CheckType.FAKELAG_B, 100.0D);
        fail(CheckType.BACKTRACK_E, 100.0D);
        assertEquals(2.0D, score.maxScore(), 1e-12);
        assertEquals(1, score.failures());
        at(14);
        fail(CheckType.BACKTRACK_E, 100.0D);
        assertEquals(1, score.failures());
        at(15);
        fail(CheckType.FAKELAG_B, 100.0D);
        assertEquals(2, score.failures());
        assertEquals(2.0D, score.maxScore(), 1e-12);
    }
}
