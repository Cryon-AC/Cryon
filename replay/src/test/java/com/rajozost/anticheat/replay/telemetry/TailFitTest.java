package com.rajozost.anticheat.replay.telemetry;

import com.rajozost.anticheat.core.telemetry.TailSample;
import com.rajozost.anticheat.core.telemetry.TelemetryDay;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TailFitTest {

    private static TailSample sample(int n, int keep, java.util.function.DoubleSupplier draw) {
        TailSample s = new TailSample(keep);
        for (int i = 0; i < n; i++) {
            s.offer(draw.getAsDouble());
        }
        return s;
    }

    @Test
    void exponentialTailGivesItsQuantile() {
        Random r = new Random(1);
        TailSample s = sample(20_000, 256, () -> -Math.log(1.0D - r.nextDouble()));
        TailFit fit = TailFit.fit(s.values(), s.offered());
        assertEquals(0.0D, fit.xi, 0.15D);
        // P(X > x) = 1e-5 for Exp(1): x = 11.51; per tail value p = 1e-5 * n / k.
        double level = fit.level(1e-5D * s.offered() / fit.k);
        assertEquals(-Math.log(1e-5D), level, 1.5D);
    }

    @Test
    void boundedTailStaysBelowItsCeiling() {
        Random r = new Random(2);
        // Legit reach-like values: at most 2.9.
        TailSample s = sample(50_000, 256, () -> 2.9D * Math.sqrt(r.nextDouble()));
        TailFit fit = TailFit.fit(s.values(), s.offered());
        assertTrue(fit.xi < 0.0D, "xi " + fit.xi);
        assertEquals(2.9D, fit.endPoint(), 0.02D);
        double level = fit.levelForRate(1e-4D, 10_000D);
        assertTrue(level > s.max() - 0.01D && level <= fit.endPoint() + 1e-9, "level " + level);
    }

    @Test
    void tooFewValuesAndFlatTails() {
        assertNull(TailFit.fit(new double[]{1, 2, 3}, 3));
        double[] flat = new double[20];
        java.util.Arrays.fill(flat, 16.0D);
        TailFit fit = TailFit.fit(flat, 500);
        assertEquals(16.0D, fit.levelForRate(1e-4D, 100D), 0.0D);
        // A target looser than the data allow: the threshold itself.
        TailFit exp = TailFit.fit(new double[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}, 12);
        assertEquals(exp.u, exp.level(2.0D), 0.0D);
    }

    @Test
    void reportNamesEveryMetricAndCheck() {
        TelemetryDay d = new TelemetryDay("2026-12-16");
        d.sessions = 2000;
        d.minutes = 60_000D;
        Random r = new Random(3);
        TelemetryDay.MetricStats m = d.metric("reach.ray", "ReachA", "blocks", 3.0D);
        for (int i = 0; i < 2000; i++) {
            m.sessions.offer(2.8D * Math.sqrt(r.nextDouble()));
        }
        TelemetryDay.CheckStats c = d.check("TimerA");
        c.failures = 10;
        c.flags = 2;
        c.flaggedSessions = 1;
        String report = ThresholdReport.report(d, 1, 1e-4D);
        assertTrue(report.contains("| reach.ray | ReachA | 3 blocks | 2000 |"), report);
        assertTrue(report.contains("tighten"), report);
        assertTrue(report.contains("| TimerA | 10 | 2 | 0.03333 | 1 (0.05%) | 0 |"), report);
    }
}
