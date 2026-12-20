package com.rajozost.anticheat.core.check.combatscore;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.CombatEvidence.Signal;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CombatScoreChecksTest {

    private static final long S = 1_000_000_000L;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final List<Violation> out = new ArrayList<>();
    private final CombatScoreChecks score = new CombatScoreChecks(
            () -> CheckConfig.defaults().with(CheckType.COMBATSCORE_A, CheckConfig.COMBATSCORE_A_SETTINGS.withEnabled(true)),
            out::add);

    private void offer(long seconds, Signal s, double v) {
        ctx.evidence().offer(s, v);
        score.onClientTick(ctx, seconds * S);
    }

    @Test
    void levelsRunFromTypicalToTheCheckLimit() {
        assertEquals(0.0D, CombatScoreChecks.level(Signal.AIM_SPREAD, 5.0D), 1e-9);
        assertEquals(0.5D, CombatScoreChecks.level(Signal.AIM_SPREAD, 2.0D), 1e-9);
        assertEquals(1.0D, CombatScoreChecks.level(Signal.AIM_SPREAD, 0.2D), 1e-9);
        assertEquals(0.0D, CombatScoreChecks.level(Signal.CLICK_EVEN, 0.30D), 1e-9);
        assertEquals(1.0D, CombatScoreChecks.level(Signal.CLICK_EVEN, 0.83D), 1e-9);
        assertEquals(0.5D, CombatScoreChecks.level(Signal.KB_HIT_TIMING, -4.0D), 1e-9);
    }

    @Test
    void oneGroupAloneNeverFails() {
        for (int i = 0; i < 20; i++) {
            offer(10 + i * 6L, Signal.CLICK_EVEN, 1.0D);
        }
        // Both aim signals at their limit are still one group: the same hand.
        offer(200, Signal.AIM_SPREAD, 0.5D);
        offer(201, Signal.AIM_OVERSHOOT, 0.0D);
        assertTrue(out.isEmpty());
    }

    @Test
    void closetAuraBelowEveryLimitFails() {
        // AimI passes (1.3 > 1.0), AutoClickerD passes (0.78 < 0.83): levels 0.85 and 0.82.
        offer(10, Signal.AIM_SPREAD, 1.3D);
        assertTrue(out.isEmpty());
        offer(12, Signal.CLICK_EVEN, 0.78D);
        assertEquals(1, out.size());
        assertEquals(CheckType.COMBATSCORE_A, out.get(0).check);
        assertFalse(out.get(0).confirmed);
        assertTrue(out.get(0).detail.contains("aim spread 1.30deg"), out.get(0).detail);
        // Cooldown: nothing within 5 s, the next failure after it confirms.
        offer(14, Signal.CLICK_EVEN, 0.79D);
        assertEquals(1, out.size());
        offer(18, Signal.ACCURACY, 0.9D);
        assertEquals(2, out.size());
        assertTrue(out.get(1).confirmed);
    }

    @Test
    void typicalPlayerAtTheEdgeOfOneMeasurementPasses() {
        // Legit maximum on the corpus: one measurement at its edge, another typical (sum 0.93 at most).
        offer(10, Signal.CLICK_EVEN, 0.81D);
        offer(11, Signal.ACCURACY, 0.75D);
        offer(12, Signal.AIM_SPREAD, 2.6D);
        assertTrue(out.isEmpty());
    }

    @Test
    void oldMeasurementsFade() {
        offer(10, Signal.AIM_SPREAD, 1.3D);
        // Three half-lives later the aim level is 0.85 / 8 = 0.11, under the 0.25 a group needs.
        offer(190, Signal.CLICK_EVEN, 0.83D);
        assertTrue(out.isEmpty());
    }

    private void nearMiss(CheckType type, double buffer, boolean confirmed) {
        score.onViolation(new Violation(type, ctx.uuid(), "p", 1, confirmed, buffer, 0.1D, "", 0L));
    }

    @Test
    void nearMissOfAReachCheckJoinsAnAimMeasurement() {
        // ReachA failed once without confirming (buffer 2 of 2.5 = 0.8) while AimI passes at 1.3 deg (0.85).
        double threshold = CheckConfig.defaults().get(CheckType.REACH_A).threshold;
        offer(10, Signal.AIM_SPREAD, 1.3D);
        nearMiss(CheckType.REACH_A, 0.8D * threshold, false);
        score.onClientTick(ctx, 11 * S);
        assertEquals(1, out.size());
        assertTrue(out.get(0).detail.contains("ReachA near miss (0.80)"), out.get(0).detail);
    }

    @Test
    void nearMissesOfOneGroupCountOnce() {
        // KillAura and Aim are the same hand as the aim measurements: one group, never a failure alone.
        offer(10, Signal.AIM_SPREAD, 1.1D);
        nearMiss(CheckType.AIM_I, 100.0D, true);
        nearMiss(CheckType.KILLAURA_A, 100.0D, true);
        score.onClientTick(ctx, 11 * S);
        assertTrue(out.isEmpty());
        assertFalse(CombatScoreChecks.counts(CheckType.COMBATSCORE_A));
        assertFalse(CombatScoreChecks.counts(CheckType.LAGSCORE_A));
        assertFalse(CombatScoreChecks.counts(CheckType.TIMER_A));
        assertTrue(CombatScoreChecks.counts(CheckType.HITBOX_C));
    }

    @Test
    void hitSelectShareRunsFromAQuarterToHitSelectA() {
        assertEquals(0.0D, CombatScoreChecks.level(Signal.HIT_SELECT, 0.15D), 1e-9);
        assertEquals(1.0D, CombatScoreChecks.level(Signal.HIT_SELECT, 0.90D), 1e-9);
        // A deliberate hand timing one hit per knockback (keepsprint traces, 0.45 at most): 0.31.
        assertEquals(0.31D, CombatScoreChecks.level(Signal.HIT_SELECT, 0.45D), 0.01D);
    }
}
