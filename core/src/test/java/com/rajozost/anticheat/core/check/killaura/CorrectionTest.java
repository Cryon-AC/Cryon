package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AimM: a smoothing assist closes a share of the angle to the target each tick with no momentum, also when it plays
 * its whole mouse counts out over the frames of the tick (bit-exact mouse turns, the red team's
 * {@code aim-smoothing-frames}). The hand of {@link KillAuraSimulation} at every legit profile and at 8-25 FPS with
 * stutters never fails.
 */
class CorrectionTest {

    private static final int SEEDS = 10;

    static final class Run {
        final KillAuraChecks checks;
        double firstConfirm = -1;

        Run(Profile p, long seed) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            long[] now = {0};
            ctx.addTickListener((pp, nanos) -> now[0] = nanos);
            checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                if (v.check == CheckType.AIM_M && v.confirmed && firstConfirm < 0) {
                    firstConfirm = now[0] / 1e9;
                }
            });
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            new KillAuraSimulation(p, seed).run(ctx);
        }
    }

    /** Clients under 30 FPS, steady and with a stutter every 2 s: ticks without a frame before them. */
    static List<Profile> lowFps() {
        List<Profile> list = new ArrayList<>();
        for (double fps : new double[]{8, 12, 15, 18, 21, 25}) {
            Profile p = new Profile().named(fps + " fps");
            p.fps = fps;
            list.add(p);
            Profile s = new Profile().named(fps + " fps, stutters");
            s.fps = fps;
            s.stutterPerSecond = 0.5;
            list.add(s);
        }
        return list;
    }

    static Profile assist(double min, double max, double noise) {
        Profile p = new Profile().named(String.format("smooth %.2f-%.2f, noise %.1f", min, max, noise));
        p.aura = Aura.SMOOTH;
        p.smoothMin = min;
        p.smoothMax = max;
        p.smoothNoiseDeg = noise;
        p.smoothMouseCounts = true;
        p.smoothFrames = true;
        return p;
    }

    @Test
    void legitimateClientsNeverFail() {
        List<Profile> all = new ArrayList<>(KillAuraChecksTest.legitProfiles());
        all.addAll(lowFps());
        StringBuilder out = new StringBuilder(String.format("AimM, legit, %d seeds: judged windows, largest score%n",
                SEEDS));
        for (Profile p : all) {
            double max = Double.NEGATIVE_INFINITY;
            long judged = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                Run r = new Run(p, seed);
                assertEquals(0, r.checks.failures(CheckType.AIM_M), p + " seed " + seed + ": score "
                        + r.checks.correctionScore());
                max = Math.max(max, r.checks.correctionScore());
                judged += r.checks.judged(CheckType.AIM_M);
            }
            out.append(String.format("  %-30s %4d  %.3f%n", p, judged, max));
        }
        System.out.print(out);
    }

    @Test
    void smoothingSpreadOverFramesIsConfirmed() {
        StringBuilder out = new StringBuilder("AimM, assist spread over the frames, 5 seeds x 2 min: confirmed, "
                + "seconds to the first confirmation (worst)\n");
        double[][] settings = {{0.25, 0.25}, {0.3, 0.3}, {0.4, 0.4}, {0.6, 0.6}, {1.0, 1.0}, {0.64, 1.0},
                {0.2, 0.4}};
        for (double[] share : settings) {
            for (double noise : new double[]{0.0, 1.5, 3.0}) {
                Profile p = assist(share[0], share[1], noise);
                int confirmed = 0;
                double worst = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Run r = new Run(p, seed);
                    if (r.firstConfirm >= 0) {
                        confirmed++;
                        worst = Math.max(worst, r.firstConfirm);
                    }
                }
                out.append(String.format("  %-30s %d/5  %.0f s%n", p, confirmed, worst));
                assertTrue(confirmed >= (share[0] >= 0.4 ? 5 : 4), p + ": confirmed in " + confirmed + " of 5");
            }
        }
        System.out.print(out);
    }

    @Test
    void smoothingInOneFrameAndWithGcdFixIsConfirmedToo() {
        for (int mode = 0; mode < 2; mode++) {
            Profile p = assist(0.5, 0.5, 1.0).named(mode == 0 ? "once per tick" : "GCD fix");
            p.smoothFrames = false;
            p.smoothMouseCounts = mode == 0;
            for (long seed = 1; seed <= 5; seed++) {
                Run r = new Run(p, seed);
                assertTrue(r.firstConfirm >= 0, p + " seed " + seed + ": score " + r.checks.correctionScore());
            }
        }
    }
}
