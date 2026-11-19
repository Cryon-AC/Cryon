package com.rajozost.anticheat.core.check.regen;

import com.rajozost.anticheat.core.check.CheckConfig;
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
    private final RegenChecks checks = new RegenChecks(CheckConfig::defaults, raised::add, h.timer);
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
}
