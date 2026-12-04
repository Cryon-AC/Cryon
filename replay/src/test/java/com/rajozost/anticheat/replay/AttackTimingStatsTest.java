package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.Arrays;

/** Opt-in research: where in the tick attacks arrive. -Dattacktiming=<dir> -Dattacktiming.out=<file>. */
class AttackTimingStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "attacktiming", matches = ".+")
    void stats() throws Exception {
        try (PrintWriter out = new PrintWriter(System.getProperty("attacktiming.out", "attacktiming.tsv"), "UTF-8")) {
            out.println("file\tattacks\tp50_ms\tp90_ms\tp99_ms\tmax_ms\tgt5\tgt10\tgt20\tflyGapP50\tflyGapP90");
            walk(new File(System.getProperty("attacktiming")), out);
        }
    }

    private static void walk(File dir, PrintWriter out) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                walk(f, out);
            } else if (f.getName().endsWith(".actrace")) {
                C c = new C();
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    new TraceReader(in).replay(c);
                } catch (Exception e) {
                    // cut off
                }
                if (c.n == 0) {
                    continue;
                }
                double[] g = Arrays.copyOf(c.gaps, c.n);
                Arrays.sort(g);
                double[] fg = Arrays.copyOf(c.fly, c.fn);
                Arrays.sort(fg);
                int gt5 = 0, gt10 = 0, gt20 = 0;
                for (double v : g) {
                    if (v > 5) gt5++;
                    if (v > 10) gt10++;
                    if (v > 20) gt20++;
                }
                out.printf("%s\t%d\t%.1f\t%.1f\t%.1f\t%.1f\t%d\t%d\t%d\t%.1f\t%.1f%n", f.getPath(), c.n, p(g, .5), p(g, .9),
                        p(g, .99), g[g.length - 1], gt5, gt10, gt20, fc(fg, .5), fc(fg, .9));
            }
        }
    }

    static double p(double[] s, double q) {
        return s[Math.min(s.length - 1, (int) (q * s.length))];
    }

    static double fc(double[] s, double q) {
        return s.length == 0 ? -1 : p(s, q);
    }

    private static final class C extends NoOpConnectionEvents {
        double[] gaps = new double[1 << 16];
        double[] fly = new double[1 << 16];
        int n;
        int fn;
        long pendingAttack = -1;
        long lastFly = -1;

        @Override
        public void clientAttack(long nanos, int entityId) {
            if (pendingAttack < 0) {
                pendingAttack = nanos;
            }
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                 float pitch, boolean onGround) {
            if (pendingAttack >= 0 && n < gaps.length) {
                gaps[n++] = (nanos - pendingAttack) / 1e6;
                if (fn < fly.length && lastFly >= 0) {
                    fly[fn++] = (nanos - lastFly) / 1e6;
                }
            }
            pendingAttack = -1;
            lastFly = nanos;
        }
    }
}
