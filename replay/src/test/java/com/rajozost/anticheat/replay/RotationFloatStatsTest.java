package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in research tool (C3/F8): replays every trace under -Drotfloat=<dir>[,<dir>] and recomputes each tick's rotation
 * with 1.8.9's float arithmetic ({@code EntityRenderer.updateCameraAndRender}, {@code Entity.setAngles}) for the
 * slider sensitivity that fits best. Writes one line per trace to -Drotfloat.out (default rotfloat.tsv).
 */
class RotationFloatStatsTest {

    private static final int CALM = 20;
    private static final int CONTEXT = 2;
    private static PrintWriter dump;

    @Test
    @EnabledIfSystemProperty(named = "rotfloat", matches = ".+")
    void stats() throws Exception {
        Map<String, String> labels = new HashMap<>();
        List<File> files = new ArrayList<>();
        for (String d : System.getProperty("rotfloat").split(",")) {
            collect(new File(d), files, labels);
        }
        long[][] hist = new long[4][81];
        String dumpPath = System.getProperty("rotfloat.dump");
        dump = dumpPath == null ? null : new PrintWriter(dumpPath, "UTF-8");
        if (dump != null) {
            dump.println("file\tlabel\ttick\taxis\tctx\tfrom\tto\tk\terr");
        }
        try (PrintWriter w = new PrintWriter(System.getProperty("rotfloat.out", "rotfloat.tsv"), "UTF-8")) {
            w.println("file\tlabel\tlegacy\tlooks\tsensK\tf1\tcalmFit\taxis\tctx\tn\texact\tpm1\tpm4\tmax\tp99\tk1n\tk1exact\tbig");
            for (File f : files) {
                Trace t;
                try {
                    t = read(f);
                } catch (Exception e) {
                    continue;
                }
                analyse(f.getName(), labels.getOrDefault(f.getName(), "?"), t, w, hist);
            }
            w.println("# histogram of (observed - single-frame) in ulps, |K| >= 10, pitch, rows: legit calm, legit combat,"
                    + " other calm, other combat; columns -40..40 (clamped)");
            if (dump != null) {
                dump.close();
            }
            for (long[] row : hist) {
                StringBuilder sb = new StringBuilder("#");
                for (long v : row) {
                    sb.append(' ').append(v);
                }
                w.println(sb);
            }
        }
    }

    private static void collect(File dir, List<File> files, Map<String, String> labels) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files, labels);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            } else if (f.getName().endsWith(".tsv")) {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    if (line.startsWith("#")) {
                        continue;
                    }
                    String[] p = line.split("\t");
                    if (p.length >= 2) {
                        labels.put(p[0].contains("/") ? p[0].substring(p[0].lastIndexOf('/') + 1) : p[0], p[1]);
                    }
                }
            }
        }
    }

    static final class Trace {
        int n;
        float[] yaw = new float[1024];
        float[] pitch = new float[1024];
        boolean[] look = new boolean[1024];
        boolean[] forced = new boolean[1024];
        boolean[] attack = new boolean[1024];
        boolean legacy;

        void add(float y, float p, boolean l, boolean fo) {
            if (n == yaw.length) {
                int s = 2 * n;
                yaw = java.util.Arrays.copyOf(yaw, s);
                pitch = java.util.Arrays.copyOf(pitch, s);
                look = java.util.Arrays.copyOf(look, s);
                forced = java.util.Arrays.copyOf(forced, s);
                attack = java.util.Arrays.copyOf(attack, s);
            }
            yaw[n] = y;
            pitch[n] = p;
            look[n] = l;
            forced[n] = fo;
            n++;
        }
    }

    private static Trace read(File file) throws Exception {
        Trace t = new Trace();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            boolean[] attacked = {false};
            ctx.addAttackListener((p, r) -> attacked[0] = true);
            ctx.addTickListener((p, nanos) -> {
                t.add(p.self().yaw(), p.self().pitch(), p.self().hasLook(), p.rotationForcedThisTick());
                t.attack[t.n - 1] = attacked[0];
                attacked[0] = false;
                t.legacy |= p.legacyClient();
            });
            try {
                reader.replay(ctx);
            } catch (java.io.EOFException e) {
                // Cut off: keep what was read.
            }
        }
        return t;
    }

    static float f1(float sens) {
        float f = sens * 0.6F + 0.2F;
        return f * f * f * 8.0F;
    }

    static float yawFrame(float yaw, int counts, float f1) {
        float f2 = (float) counts * f1;
        return (float) ((double) yaw + (double) f2 * 0.15D);
    }

    static float pitchFrame(float pitch, int counts, float f1) {
        float f3 = (float) counts * f1;
        float p = (float) ((double) pitch - (double) f3 * 0.15D);
        return p < -90.0F ? -90.0F : (p > 90.0F ? 90.0F : p);
    }

    /** (observed - single frame) in ulps of the larger endpoint, or NaN when no whole count fits at all. */
    static double err(float from, float to, float f1, boolean pitch, int[] kOut) {
        double s = (double) f1 * 0.15D;
        double d = (double) to - (double) from;
        long k = Math.round(pitch ? -d / s : d / s);
        if (Math.abs(k) > 100000) {
            return Double.NaN;
        }
        kOut[0] = (int) k;
        float v = pitch ? pitchFrame(from, (int) k, f1) : yawFrame(from, (int) k, f1);
        double u = Math.ulp(Math.max(Math.abs(from), Math.abs(to)));
        return ((double) to - (double) v) / u;
    }

    private static boolean[] context(Trace t, int window) {
        boolean[] near = new boolean[t.n];
        int last = -1000000;
        for (int i = 0; i < t.n; i++) {
            if (t.attack[i]) {
                last = i;
            }
            near[i] = i - last <= window;
        }
        last = 1000000;
        for (int i = t.n - 1; i >= 0; i--) {
            if (t.attack[i]) {
                last = i;
            }
            near[i] |= last - i <= window;
        }
        return near;
    }

    private static void analyse(String name, String label, Trace t, PrintWriter w, long[][] hist) {
        boolean[] notCalm = context(t, CALM);
        boolean[] combat = context(t, CONTEXT);
        // Best slider sensitivity: most calm pitch transitions within 40 ulps of a single frame.
        int bestK = -1;
        int bestFit = -1;
        int calmN = 0;
        int[] k = new int[1];
        for (int sk = 0; sk <= 142; sk++) {
            float f1 = f1((float) sk / 142.0F);
            int fit = 0;
            int n = 0;
            for (int i = 1; i < t.n; i++) {
                if (!usable(t, i) || notCalm[i] || t.pitch[i] == t.pitch[i - 1] || Math.abs(t.pitch[i]) > 75.0F
                        || Math.abs(t.pitch[i - 1]) > 75.0F) {
                    continue;
                }
                n++;
                double e = err(t.pitch[i - 1], t.pitch[i], f1, true, k);
                if (!Double.isNaN(e) && k[0] != 0 && Math.abs(e) <= 40.0D) {
                    fit++;
                }
            }
            calmN = n;
            if (fit > bestFit) {
                bestFit = fit;
                bestK = sk;
            }
        }
        float f1 = f1((float) bestK / 142.0F);
        double calmFit = calmN == 0 ? 0.0D : (double) bestFit / calmN;
        boolean legit = label.startsWith("legit");
        for (int axis = 0; axis < 2; axis++) {
            for (int c = 0; c < 2; c++) {
                List<Double> errs = new ArrayList<>();
                int k1n = 0;
                int k1exact = 0;
                int big = 0;
                for (int i = 1; i < t.n; i++) {
                    if (!usable(t, i)) {
                        continue;
                    }
                    boolean inCombat = combat[i];
                    boolean calm = !notCalm[i];
                    if (c == 0 ? !calm : !inCombat) {
                        continue;
                    }
                    float a = axis == 0 ? t.pitch[i - 1] : t.yaw[i - 1];
                    float b = axis == 0 ? t.pitch[i] : t.yaw[i];
                    if (a == b || (axis == 0 && (Math.abs(a) > 75.0F || Math.abs(b) > 75.0F))) {
                        continue;
                    }
                    double e = err(a, b, f1, axis == 0, k);
                    if (Double.isNaN(e) || k[0] == 0) {
                        big++;
                        continue;
                    }
                    if (Math.abs(e) > 1000.0D) {
                        big++;
                        continue;
                    }
                    errs.add(e);
                    if (dump != null) {
                        dump.printf("%s\t%s\t%d\t%s\t%s\t%s\t%s\t%d\t%.1f%n", name, label, i, axis == 0 ? "p" : "y",
                                c == 0 ? "calm" : "combat", Float.toString(a), Float.toString(b), k[0], e);
                    }
                    if (Math.abs(k[0]) == 1) {
                        k1n++;
                        if (e == 0.0D) {
                            k1exact++;
                        }
                    }
                    if (axis == 0 && Math.abs(k[0]) >= 10) {
                        int row = (legit ? 0 : 2) + c;
                        int col = (int) Math.max(-40, Math.min(40, Math.round(e))) + 40;
                        hist[row][col]++;
                    }
                }
                int n = errs.size();
                int exact = 0;
                int pm1 = 0;
                int pm4 = 0;
                double max = 0.0D;
                double[] abs = new double[n];
                for (int j = 0; j < n; j++) {
                    double e = Math.abs(errs.get(j));
                    abs[j] = e;
                    exact += e == 0.0D ? 1 : 0;
                    pm1 += e <= 1.0D ? 1 : 0;
                    pm4 += e <= 4.0D ? 1 : 0;
                    max = Math.max(max, e);
                }
                java.util.Arrays.sort(abs);
                double p99 = n == 0 ? 0.0D : abs[Math.min(n - 1, (int) (0.99D * n))];
                w.printf("%s\t%s\t%b\t%d\t%d\t%.9g\t%.3f\t%s\t%s\t%d\t%.3f\t%.3f\t%.3f\t%.1f\t%.1f\t%d\t%d\t%d%n", name,
                        label, t.legacy, t.n, bestK, (double) f1, calmFit, axis == 0 ? "pitch" : "yaw",
                        c == 0 ? "calm" : "combat", n, n == 0 ? 0.0D : (double) exact / n,
                        n == 0 ? 0.0D : (double) pm1 / n, n == 0 ? 0.0D : (double) pm4 / n, max, p99, k1n, k1exact, big);
            }
        }
    }

    private static boolean usable(Trace t, int i) {
        return t.look[i] && t.look[i - 1] && !t.forced[i];
    }
}
