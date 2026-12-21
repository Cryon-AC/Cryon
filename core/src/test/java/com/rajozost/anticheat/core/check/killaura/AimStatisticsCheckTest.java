package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AimStatisticsCheckTest {
    @Test
    void constantSpeedAndChangingDirectionHaveDifferentEntropy() {
        AimStatisticsCheck.Window constant = new AimStatisticsCheck.Window();
        AimStatisticsCheck.Window varied = new AimStatisticsCheck.Window();
        for (int i = 1; i <= 256; i++) {
            constant.add(2, 1, 2, 1);
            varied.add(i % 7 + 1, i % 5 + 1, i % 11 + 1, i % 3 + 1);
        }
        assertEquals(256, constant.count);
        assertEquals(0, constant.entropy());
        assertEquals(0, constant.countEntropy());
        assertTrue(constant.bothAxes());
        assertEquals(0, constant.correlation());
        assertTrue(varied.entropy() > 1);
        assertTrue(varied.countEntropy() > 1);
        varied.clear();
        assertEquals(0, varied.count);
        assertEquals(0, varied.entropy());
    }

    @Test
    void lowFrameRateAndLegacyProtocolControls() {
        for (int protocol : new int[]{4, 5, 47}) {
            for (double fps : new double[]{8, 15, 20}) {
                KillAuraSimulation.Profile p = KillAuraChecksTest.longFights(new KillAuraSimulation.Profile());
                p.fps = fps;
                p.sensitivity = 1.0F;
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                ctx.clientVersion(0L, protocol);
                KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
                ctx.addAttackListener(checks); ctx.addTickListener(checks);
                new KillAuraSimulation(p, 1).run(ctx);
                assertEquals(0, checks.failures(CheckType.AIM_N), "protocol " + protocol + ", fps " + fps);
            }
        }
    }

    @Test
    void statisticalAssistProfileConfirms() {
        KillAuraSimulation.Profile p = KillAuraChecksTest.longFights(new KillAuraSimulation.Profile()
                .named("statistical assist").aura(KillAuraSimulation.Aura.SMOOTH));
        p.smoothShape = KillAuraSimulation.SmoothShape.LINEAR;
        p.smoothMin = .12; p.smoothMax = .4; p.smoothNoiseDeg = .05;
        p.smoothMouseCounts = true; p.smoothFrames = true;
        int confirmed = 0;
        for (int seed = 1; seed <= 3; seed++) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
            ctx.addAttackListener(checks); ctx.addTickListener(checks);
            new KillAuraSimulation(p, seed).run(ctx);
            System.out.printf("AimN seed %d: %d windows, %d failed, %d confirmed%n", seed,
                    checks.judged(CheckType.AIM_N), checks.failures(CheckType.AIM_N), checks.violations(CheckType.AIM_N));
            for (CheckType other : CheckType.values()) {
                if (other.family().equals("Aim") && other != CheckType.AIM_N) {
                    assertEquals(0, checks.violations(other), other.id());
                }
            }
            confirmed += checks.violations(CheckType.AIM_N);
        }
        assertTrue(confirmed > 0);
    }
}
