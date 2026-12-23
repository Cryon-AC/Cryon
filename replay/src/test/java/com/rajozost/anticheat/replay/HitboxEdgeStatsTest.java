package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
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
 * Opt-in research tool for the look interpretations: per trace, the hits each look interpretation (yaw source x trig) explains within
 * reach, and how many hits the player's best interpretation leaves out.
 * Run: ./gradlew :replay:test --tests '*HitboxEdgeStatsTest*' -Dedgestats=<dirs> -Dedgestats.out=<file>.
 */
class HitboxEdgeStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "edgestats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("edgestats").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("edgestats.out", "edgestats.tsv"), "UTF-8")) {
            out.println("file\tok\thits\tmisses\tbest\tbestHits\tleftOut\tperInterp\tlog");
            for (File f : files) {
                try {
                    run(f, out);
                } catch (Exception e) {
                    out.println(f + "\tERROR " + e);
                }
                out.flush();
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

    private static void run(File file, PrintWriter out) throws Exception {
        int n = AttackGeometry.INTERPRETATIONS;
        int[] per = new int[n];
        int[] c = new int[5];
        double[] mx = {0};
        StringBuilder log = new StringBuilder();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener((p, r) -> {
                if (r.status != AttackResult.Status.OK || r.spectatorPossible) {
                    return;
                }
                c[0]++;
                double e = Math.max(r.requiredExpansion, r.reachExpansion);
                if (e > 0 && e <= 0.01) {
                    c[3]++;
                    mx[0] = Math.max(mx[0], e);
                }
                if (e > 0.01) {
                    c[4]++;
                }
                int m = r.reachInterpretations;
                if (m == 0) {
                    c[2]++;
                    return;
                }
                c[1]++;
                if (m != (1 << n) - 1 && log.length() < 600) {
                    log.append(Integer.toHexString(m)).append(',');
                }
                for (int i = 0; i < n; i++) {
                    if ((m & (1 << i)) != 0) {
                        per[i]++;
                    }
                }
            });
            reader.replay(ctx);
        }
        int best = 0;
        for (int i = 1; i < n; i++) {
            if (per[i] > per[best]) {
                best = i;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int v : per) {
            sb.append(v).append(' ');
        }
        out.printf("%s\t%d\t%d\t%d\t%d\t%d\t%d\t%s\t%d\t%d\t%.5f%n", file.getName(), c[0], c[1], c[2], best, per[best],
                c[1] - per[best], sb.toString().trim(), c[3], c[4], mx[0]);
    }
}
