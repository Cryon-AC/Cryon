package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.CombatEvidence.Signal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.File;
import java.io.FileInputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in research tool for CombatScoreA: for every trace under -Dcombatscore=<dir1>:<dir2>... (recursive), every
 * combat measurement the score reads (count, 10th/50th/90th percentile, the most extreme value toward cheating) and
 * CombatScoreA's failures. One TSV row per trace. Run: ./gradlew :replay:test --tests '*CombatScoreStatsTest*'
 * -Dcombatscore=<dirs> -Dcombatscore.out=<file>.
 */
class CombatScoreStatsTest {

    /** Signals where a low value is suspicious. */
    private static boolean low(Signal s) {
        return s == Signal.AIM_SPREAD || s == Signal.AIM_OVERSHOOT || s == Signal.KB_HIT_TIMING;
    }

    @Test
    @EnabledIfSystemProperty(named = "combatscore", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("combatscore").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        try (PrintWriter out = new PrintWriter(System.getProperty("combatscore.out", "combatscore.tsv"), "UTF-8")) {
            StringBuilder h = new StringBuilder("file\tscoreFails\tscoreConfirmed\tmaxScore");
            for (Signal s : Signal.ALL) {
                h.append('\t').append(s).append("_n\t").append(s).append("_p10\t").append(s).append("_p50\t")
                        .append(s).append("_p90\t").append(s).append("_worst");
            }
            out.println(h);
            for (File f : files) {
                try {
                    out.println(row(f, cfg));
                } catch (Exception e) {
                    out.println(f.getPath() + "\tERROR " + e);
                }
                out.flush();
            }
        }
    }

    private static void collect(File f, List<File> files) {
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) {
                    collect(c, files);
                }
            }
        } else if (f.getName().endsWith(".actrace")) {
            files.add(f);
        }
    }

    private static String row(File f, CheckConfig cfg) throws Exception {
        List<List<Double>> values = new ArrayList<>();
        for (int i = 0; i < Signal.ALL.length; i++) {
            values.add(new ArrayList<>());
        }
        int[] fails = new int[2];
        String[] summary = new String[1];
        CorpusTest.run("", f.getName(), () -> new FileInputStream(f), "pending", "", () -> cfg,
                new CorpusTest.Probe() {
                    @Override
                    public void onViolation(Violation v) {
                        if (v.check == CheckType.COMBATSCORE_A) {
                            fails[0]++;
                            fails[1] += v.confirmed ? 1 : 0;
                        }
                    }

                    @Override
                    public ConnectionEvents tap() {
                        return new NoOpConnectionEvents();
                    }

                    @Override
                    public void attach(PlayerContext ctx) {
                        ctx.evidence().setObserver((s, v) -> values.get(s.ordinal()).add(v));
                    }

                    @Override
                    public void summary(String line) {
                        summary[0] = line;
                    }
                });
        String max = "0";
        if (summary[0] != null) {
            int i = summary[0].indexOf("CombatScoreA");
            if (i >= 0) {
                int m = summary[0].indexOf("max ", i);
                max = summary[0].substring(m + 4, summary[0].indexOf(')', m));
            }
        }
        StringBuilder b = new StringBuilder(f.getPath()).append('\t').append(fails[0]).append('\t').append(fails[1])
                .append('\t').append(max);
        for (Signal s : Signal.ALL) {
            List<Double> v = values.get(s.ordinal());
            double[] a = new double[v.size()];
            for (int i = 0; i < a.length; i++) {
                a[i] = v.get(i);
            }
            Arrays.sort(a);
            b.append('\t').append(a.length);
            if (a.length == 0) {
                b.append("\t\t\t\t");
                continue;
            }
            b.append(String.format("\t%.3f\t%.3f\t%.3f\t%.3f", a[(int) (a.length * 0.1)], a[a.length / 2],
                    a[Math.min(a.length - 1, (int) (a.length * 0.9))], low(s) ? a[0] : a[a.length - 1]));
        }
        return b.toString();
    }
}
