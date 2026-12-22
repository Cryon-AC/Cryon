package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Refits {@link HumanHand#CORPUS} and {@link HumanClicks}' fatigue limits to the legit corpus
 * ({@code docs/HUMAN-MODEL.md}).
 * {@code ./gradlew :replay:test --tests '*HumanFitTool*' -Dhumanfit=all} (or trace names, comma-separated);
 * {@code -Dhumanfit.refine=true} searches only near the current values, {@code -Dhumanfit.iters} (250). Prints the new
 * {@code Skill} lines to paste; {@link HumanModelTest} then judges them on seeds the fit never saw.
 */
class HumanFitTool {

    /** Search bounds, in {@link #vector} order. Motor noise at least 5 % of a movement (endpoint scatter). */
    private static final double[] LO = {40, 0, 0.5, 0.3, 30, 0.05, 0, 0.3, 300, 0.2, 0, 0, 30, -10, 0, 0};
    private static final double[] HI = {220, 1, 1.3, 8, 300, 0.6, 1.5, 5, 4000, 0.9, 0.4, 1.0, 320, 10, 250, 0.5};
    private static final long[] SEEDS = {11, 22, 33, 44, 55, 66, 77, 88};
    private static final long[] FRESH = {101, 202, 303, 404};

    @Test
    @EnabledIfSystemProperty(named = "humanfit", matches = ".+")
    void fitHands() throws Exception {
        String only = System.getProperty("humanfit");
        int iters = Integer.getInteger("humanfit.iters", 250);
        boolean refine = Boolean.getBoolean("humanfit.refine");
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors()));
        List<Future<String>> out = new ArrayList<>();
        for (HumanHand.Skill base : HumanHand.CORPUS) {
            if (!only.equals("all") && !Arrays.asList(only.split(",")).contains(base.trace)) {
                continue;
            }
            HumanModelTest.Recorded real = HumanModelTest.record(base.trace);
            out.add(pool.submit(() -> fit(base, real, iters, refine)));
        }
        for (Future<String> f : out) {
            System.out.print(f.get());
        }
        pool.shutdown();
        for (HumanClicks.Skill k : HumanClicks.CORPUS) {
            System.out.println(String.format(Locale.ROOT, "%s: fatigueMax %.2f", k.trace, fatigueReached(k)));
        }
    }

    private static String fit(HumanHand.Skill base, HumanModelTest.Recorded real, int iters, boolean refine) {
        HumanModelTest.Features r = HumanModelTest.features(real, real.yaw, real.pitch);
        double[] cr = HumanModelTest.correction(real, real.yaw, real.pitch);
        Random rnd = new Random(base.trace.hashCode());
        double[] best = vector(base);
        double bestCost = cost(real, r, cr, skill(base, best), SEEDS);
        for (int it = 0; it < iters; it++) {
            double[] v = best.clone();
            int changes = 1 + rnd.nextInt(3);
            double size = refine ? (it < iters / 3 ? 0.08D : 0.04D) : it < iters / 2 ? 0.15D : 0.06D;
            for (int q = 0; q < changes; q++) {
                int p = rnd.nextInt(v.length);
                v[p] = Math.max(LO[p], Math.min(HI[p], v[p] + rnd.nextGaussian() * (HI[p] - LO[p]) * size));
            }
            double c = cost(real, r, cr, skill(base, v), SEEDS);
            if (c < bestCost) {
                bestCost = c;
                best = v;
            }
        }
        StringBuilder line = new StringBuilder(String.format(Locale.ROOT,
                "// %s: cost %.3f (fit), %.3f (fresh seeds)%n", base.trace, bestCost,
                cost(real, r, cr, skill(base, best), FRESH)));
        line.append("new Skill(\"").append(base.trace).append("\", ").append(base.sensitivity).append('F');
        for (double x : best) {
            line.append(", ").append(String.format(Locale.ROOT, "%.3g", x));
        }
        return line.append("),\n").toString();
    }

    /**
     * The fit's objective over replays with {@code seeds}: mean KS of the four per-tick distributions (and any over
     * 0.2), the rest share (hard beyond 0.03), direction changes, AimM's share and momentum, and the ticks AimM can fit
     * (runs of turns) under 80 % of the player's.
     */
    private static double cost(HumanModelTest.Recorded real, HumanModelTest.Features r, double[] cr, HumanHand.Skill s,
                               long[] seeds) {
        double ks = 0.0D;
        double worst = 0.0D;
        double rest = 0.0D;
        double direction = 0.0D;
        double share = 0.0D;
        double momentum = 0.0D;
        double coverage = 0.0D;
        for (long seed : seeds) {
            float[][] model = HumanModelTest.playHand(real, s, new Random(seed));
            HumanModelTest.Features m = HumanModelTest.features(real, model[0], model[1]);
            double[] k = {HumanModelTest.ks(r.turnYaw, m.turnYaw), HumanModelTest.ks(r.turnPitch, m.turnPitch),
                    HumanModelTest.ks(r.errorYaw, m.errorYaw), HumanModelTest.ks(r.errorPitch, m.errorPitch)};
            ks += (k[0] + k[1] + k[2] + k[3]) / 4.0D / seeds.length;
            worst += Math.max(Math.max(k[0], k[1]), Math.max(k[2], k[3])) / seeds.length;
            rest += Math.abs(m.restYaw - r.restYaw) / seeds.length;
            direction += Math.abs(m.directionChanges - r.directionChanges) / seeds.length;
            double[] c = HumanModelTest.correction(real, model[0], model[1]);
            share += (c[3] == c[3] ? c[3] : 0.5D) / seeds.length;
            momentum += (c[4] == c[4] ? c[4] : 0.0D) / seeds.length;
            coverage += (cr[2] > 0 ? Math.min(1.0D, c[2] / cr[2]) : 1.0D) / seeds.length;
        }
        double realShare = cr[3] == cr[3] ? cr[3] : share;
        double realMomentum = cr[4] == cr[4] ? cr[4] : momentum;
        return ks + 2.0D * Math.max(0.0D, worst - 0.2D) + 8.0D * Math.max(0.0D, rest - 0.03D) + 3.0D * rest
                + 2.0D * direction + 2.0D * (Math.abs(share - realShare) + Math.abs(momentum - realMomentum))
                + 2.0D * Math.max(0.0D, 0.8D - coverage);
    }

    /** The most the clicker's fatigue grew while it clicked through the trace's own series (20 seeds, no limit). */
    private static double fatigueReached(HumanClicks.Skill k) throws Exception {
        HumanModelTest.Recorded real = HumanModelTest.record(k.trace);
        int[] ticks = Arrays.copyOf(real.clickTicks, real.clicks);
        HumanClicks.Skill open = new HumanClicks.Skill(k.trace, k.meanMs, k.cv, k.doubleShare, k.hesitationShare,
                k.hesitationMs, k.fatiguePer10s, Double.MAX_VALUE);
        double most = 0.0D;
        for (long seed = 0; seed < 20; seed++) {
            HumanClicks clicks = new HumanClicks(open, new Random(seed));
            double last = Double.NaN;
            int s = 0;
            while (s < ticks.length) {
                int e = s;
                while (e + 1 < ticks.length && ticks[e + 1] - ticks[e] <= 10) {
                    e++;
                }
                double t = ticks[s] * 50.0D;
                if (last == last) {
                    clicks.stop(last);
                }
                clicks.start(t);
                while (t < ticks[e] * 50.0D) {
                    t += clicks.interval();
                    most = Math.max(most, clicks.slowdown());
                }
                last = t;
                s = e + 1;
            }
        }
        return most;
    }

    private static double[] vector(HumanHand.Skill s) {
        return new double[]{s.delayMs, s.prediction, s.gain, s.deadZoneDeg, s.refractoryMs, s.motorNoise,
                s.aimNoiseDeg, s.offsetSdDeg, s.offsetTauMs, s.pitchGain, s.glancesPerSecond, s.tremorCounts,
                s.moveMs, s.pitchBiasDeg, s.inertiaMs, s.driftCounts};
    }

    private static HumanHand.Skill skill(HumanHand.Skill b, double[] v) {
        return new HumanHand.Skill(b.trace, b.sensitivity, v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9],
                v[10], v[11], v[12], v[13], v[14], v[15]);
    }
}
