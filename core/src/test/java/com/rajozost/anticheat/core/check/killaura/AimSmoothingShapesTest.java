package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.SmoothShape;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Red team item 3: smoothing assists of other shapes than a share of the angle (the red team's
 * {@code aim-smoothing-linear}, {@code -eased}, {@code -momentum}, {@code -jitter}), all played out over the frames
 * (bit-exact mouse arithmetic). Prints, per setting, in how many of 20 sessions of 2 and 10 minutes any Aim/KillAura
 * check confirmed and which. The settings are the red team's holes of 2026-12-20 and the next steps up.
 *
 * <p>Asserted: what the red team found caught on its confirmation seeds (momentum, jitter) is confirmed in most
 * 10-minute sessions. The rest is printed only: a share of the angle towards an aim point that wanders smoothly
 * (noise correlated 0.9 from tick to tick, the same model as the simulated hand's own aim) passes at shares up to 0.5
 * in 10 minutes, and the eased path at 0.28 (issue #43).
 */
class AimSmoothingShapesTest {

    private static final int SEEDS = 20;

    static Profile shape(SmoothShape shape, double strength, double momentum, double noise, double corr, int counts) {
        Profile p = new Profile().named(String.format("%s %.3f m %.2f noise %.1f corr %.2f counts %d", shape,
                strength, momentum, noise, corr, counts));
        p.aura = Aura.SMOOTH;
        p.smoothShape = shape;
        p.smoothMin = strength;
        p.smoothMax = strength;
        p.smoothMomentum = momentum;
        p.smoothNoiseDeg = noise;
        p.smoothNoiseCorr = corr;
        p.smoothNoiseCounts = counts;
        p.smoothMouseCounts = true;
        p.smoothFrames = true;
        return p;
    }

    /** Sessions out of {@link #SEEDS} with any confirmed Aim/KillAura violation, and the checks that confirmed. */
    static int confirmed(Profile p, double minutes, StringBuilder which) {
        p.durationMs = minutes * 60_000;
        Map<CheckType, Integer> by = new EnumMap<>(CheckType.class);
        int sessions = 0;
        for (long seed = 1; seed <= SEEDS; seed++) {
            boolean[] any = {false};
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                if (v.confirmed) {
                    if (!any[0]) {
                        by.merge(v.check, 1, Integer::sum);
                    }
                    any[0] = true;
                }
            });
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            new KillAuraSimulation(p, 1000 + seed).run(ctx);
            if (any[0]) {
                sessions++;
            }
        }
        by.forEach((k, v) -> which.append(' ').append(k.id()).append(' ').append(v));
        return sessions;
    }

    @Test
    void smoothingShapes() {
        Profile[] settings = {
                shape(SmoothShape.LINEAR, 5.47, 0, 2.6, 0.8, 0),
                shape(SmoothShape.LINEAR, 4.0, 0, 0, 0, 0),
                shape(SmoothShape.LINEAR, 8.0, 0, 2.6, 0.8, 0),
                shape(SmoothShape.EASED, 0.283, 0, 2.4, 0.91, 0),
                shape(SmoothShape.EASED, 0.25, 0, 0, 0, 0),
                shape(SmoothShape.EASED, 0.5, 0, 2.4, 0.91, 0),
                shape(SmoothShape.MOMENTUM, 1.0, 0.236, 2.76, 0.91, 0),
                shape(SmoothShape.MOMENTUM, 0.3, 0.5, 1.0, 0.9, 0),
                shape(SmoothShape.SHARE, 0.877, 0, 2.65, 0.75, 4),
                shape(SmoothShape.SHARE, 0.3, 0, 2.0, 0.9, 2),
                shape(SmoothShape.SHARE, 0.5, 0, 3.0, 0.9, 0),
        };
        StringBuilder out = new StringBuilder(String.format(
                "Smoothing shapes over the frames: sessions of %d with a confirmed Aim/KillAura violation%n", SEEDS));
        boolean caught = true;
        for (Profile p : settings) {
            StringBuilder w2 = new StringBuilder();
            StringBuilder w10 = new StringBuilder();
            int two = confirmed(p, 2, w2);
            int ten = confirmed(p, 10, w10);
            out.append(String.format("  %-58s 2 min %2d/%d%-22s 10 min %2d/%d%s%n", p, two, SEEDS, w2, ten, SEEDS,
                    w10));
            if ((p.smoothShape == SmoothShape.MOMENTUM && p.smoothMin == 1.0) || p.smoothNoiseCounts == 4) {
                caught &= ten >= SEEDS / 2;
            }
        }
        System.out.print(out);
        assertTrue(caught, out.toString());
    }
}
