package com.rajozost.anticheat.core.check.regen;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.fasteat.TimerBurstHarness;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RegenA on a simulated client that regenerates normally, then with packet bursts. */
class RegenChecksTest {

    private final TimerBurstHarness h = new TimerBurstHarness();
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig config = CheckConfig.defaults();
    private final RegenChecks checks = new RegenChecks(() -> config, raised::add, h.timer);
    private float health = 10.0F;

    RegenChecksTest() {
        h.ctx.addHealthListener(checks);
        h.ctx.addTickListener(checks);
        h.ctx.serverHealth(h.now(), health, 20);
    }

    private void regen(int burst) {
        h.burst(burst);
        for (int i = 0; i < 80 - burst; i++) {
            h.tick();
        }
        health += 1.0F;
        h.ctx.serverHealth(h.now(), health, 20);
    }

    @Test
    void naturalRegenPasses() {
        for (int i = 0; i < 6; i++) {
            regen(0);
        }
        // Damage and a big heal (instant health, golden apple absorption is not health) are not judged.
        h.ctx.serverHealth(h.now(), 4.0F, 20);
        h.ctx.serverHealth(h.now(), 12.0F, 20);
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(6, checks.judged());
    }

    @Test
    void burstRegenFails() {
        regen(60);
        regen(60);
        assertEquals(2, raised.size(), raised.toString());
        assertTrue(raised.get(1).confirmed);
    }

    private void oneExcessTick() {
        h.tick();
        for (int i = 0; i < 100; i++) {
            h.burst(1);
            if (h.timer.excessThisTick()) {
                return;
            }
        }
        throw new AssertionError("Expected an excess tick from the harness");
    }

    @Test
    void oneExcessTickFailsAndCleanHealingDecays() {
        oneExcessTick();
        h.ctx.serverHealth(h.now(), 11.0F, 20);
        assertEquals(1, checks.failures());
        assertEquals(2.0D, checks.buffer(), 1e-12);
        assertEquals(0, checks.violations());
        for (int i = 0; i < 160; i++) {
            h.tick();
        }
        assertEquals(2.0D, checks.buffer(), 1e-12);
        h.ctx.serverHealth(h.now(), 12.0F, 20);
        assertEquals(2, checks.judged());
        assertEquals(1, checks.failures());
        assertEquals(1.5D, checks.buffer(), 1e-12);
    }

    @Test
    void deathDamageAndLargeHealAreNotJudged() {
        h.ctx.serverHealth(h.now(), 8.0F, 20);
        h.ctx.serverHealth(h.now(), 8.0F, 20);
        h.ctx.serverHealth(h.now(), 10.0F, 20);
        h.ctx.serverHealth(h.now(), 0.0F, 20);
        h.ctx.serverHealth(h.now(), 1.0F, 20);
        assertEquals(0, checks.judged());
        h.ctx.serverHealth(h.now(), 2.0F, 20);
        assertEquals(1, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void disabledCheckDoesNotJudge() {
        config = config.with(CheckType.REGEN_A, config.get(CheckType.REGEN_A).withEnabled(false));
        oneExcessTick();
        h.ctx.serverHealth(h.now(), 11.0F, 20);
        assertEquals(0, checks.judged());
        assertEquals(0, checks.failures());
        assertTrue(raised.isEmpty());
    }

    @Test
    void ringExpiresAfterExactlyEightyCleanTicks() {
        oneExcessTick();
        // Account for any further excess from the timer before counting a clean suffix.
        int clean = 0;
        for (int i = 0; i < 300 && clean < RegenChecks.WINDOW_TICKS - 1; i++) {
            h.tick();
            clean = h.timer.excessThisTick() ? 0 : clean + 1;
        }
        assertEquals(RegenChecks.WINDOW_TICKS - 1, clean);
        h.ctx.serverHealth(h.now(), 11.0F, 20);
        assertEquals(1, checks.failures());
        h.tick();
        assertTrue(!h.timer.excessThisTick());
        h.ctx.serverHealth(h.now(), 12.0F, 20);
        assertEquals(2, checks.judged());
        assertEquals(1, checks.failures());
    }


    @Test
    void largestAllowedHealAndNextFloatHaveDifferentJudgement() {
        // A tiny positive previous health ensures subtraction preserves these exact float values.
        checks.onHealth(h.ctx, Float.MIN_NORMAL, 20, h.now());
        checks.onHealth(h.ctx, RegenChecks.STEP, 20, h.now());
        assertEquals(1, checks.judged());
        checks.onHealth(h.ctx, Float.MIN_NORMAL, 20, h.now());
        checks.onHealth(h.ctx, Math.nextUp(RegenChecks.STEP), 20, h.now());
        assertEquals(1, checks.judged());
        assertTrue(raised.isEmpty());
    }

}
