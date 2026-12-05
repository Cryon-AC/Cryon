package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in research tool: for every attack of every trace under -Dadvantage=<dir>, whether the client's held view of
 * the target gave the hit an advantage over the view a client with the floor round trip would have had (see
 * {@link AttackResult#freshRayDistance}). One TSV row per trace and tolerance (-Dadvantage.tol=0,60 in ms).
 * Run: ./gradlew :replay:test --tests '*AdvantageStatsTest*' -Dadvantage=<dir> -Dadvantage.out=<file>.
 */
class AdvantageStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "advantage", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        collect(new File(System.getProperty("advantage")), files);
        Collections.sort(files);
        String[] tols = System.getProperty("advantage.tol", "30").split(",");
        boolean hits = System.getProperty("advantage.hits") != null;
        PlayerContext.interpolationNanos = Long.parseLong(System.getProperty("advantage.interp", "100")) * 1_000_000L;
        PlayerContext.maxCalmAllowanceNanos = Long.parseLong(System.getProperty("advantage.calmcap", "1000")) * 1_000_000L;
        try (PrintWriter out = new PrintWriter(System.getProperty("advantage.out", "advantage.tsv"), "UTF-8")) {
            out.println("file\ttol_ms\tok\theld50\theld100\tfresh\tadvantage\tadv_far\tadv_miss\tmax_adv_10s\tgain_p50\tcloser\tfarther\tmean_gain");
            for (String tol : tols) {
                PlayerContext.freshToleranceNanos = Long.parseLong(tol.trim()) * 1_000_000L;
                for (File f : files) {
                    try {
                        run(f, Long.parseLong(tol.trim()), out, hits);
                    } catch (Exception e) {
                        out.println(f + "\tERROR " + e);
                    }
                    out.flush();
                }
            }
        }
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }

    private static void run(File file, long tol, PrintWriter out, boolean hits) throws Exception {
        int[] c = new int[8];
        List<Long> advTimes = new ArrayList<>();
        List<Double> gains = new ArrayList<>();
        long[] start = {-1};
        double[] gainSum = {0};
        int[] neg = {0};
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener((p, r) -> {
                if (start[0] < 0) {
                    start[0] = r.arrivalNanos;
                }
                if (r.status != AttackResult.Status.OK) {
                    return;
                }
                c[0]++;
                if (r.heldNanos > 50_000_000L) {
                    c[1]++;
                }
                if (r.heldNanos > 100_000_000L) {
                    c[2]++;
                }
                if (r.freshRayDistance == r.freshRayDistance) {
                    c[3]++;
                    double g = r.freshPointDistance - r.minPointDistance;
                    gainSum[0] += g;
                    if (g > 0.1) {
                        c[7]++;
                    } else if (g < -0.1) {
                        neg[0]++;
                    }
                }
                if (r.heldAdvantage()) {
                    c[4]++;
                    advTimes.add(r.arrivalNanos);
                    if (r.freshRayDistance == Double.POSITIVE_INFINITY) {
                        c[6]++;
                    } else {
                        c[5]++;
                        gains.add(r.freshRayDistance - r.minRayDistance);
                    }
                    if (hits) {
                        out.printf("#\t%s\t%.1f\tfloor=%.0f\theld=%.0f\tray=%.3f\tfresh=%.3f\tpoint=%.3f\tfreshPoint=%.3f%n",
                                file.getName(), (r.arrivalNanos - start[0]) / 1e9, p.latency().floorNanos(r.arrivalNanos) / 1e6, r.heldNanos / 1e6,
                                r.minRayDistance, r.freshRayDistance, r.minPointDistance, r.freshPointDistance);
                    }
                }
            });
            reader.replay(ctx);
        }
        int max = 0;
        for (int i = 0, j = 0; i < advTimes.size(); i++) {
            while (advTimes.get(i) - advTimes.get(j) > 10_000_000_000L) {
                j++;
            }
            max = Math.max(max, i - j + 1);
        }
        Collections.sort(gains);
        out.printf("%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%.3f\t%d\t%d\t%.3f%n", file.getPath().replace("/mnt/project-files/traces/", ""),
                tol, c[0], c[1], c[2], c[3], c[4], c[5], c[6], max, gains.isEmpty() ? 0 : gains.get(gains.size() / 2),
                c[7], neg[0], c[3] == 0 ? 0 : gainSum[0] / c[3]);
    }
}
