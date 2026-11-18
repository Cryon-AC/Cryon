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
 * Opt-in research tool for the Reach/Hitbox model: for every trace under -Dreachstats=<dir1>:<dir2>..., per trig
 * implementation set and slack, the evaluated attacks, the largest legitimate ray and nearest-point distance, and how
 * many attacks would fail ReachA (ray beyond reach), ReachB (point beyond reach), HitboxA (ray misses) and HitboxB
 * (box must grow to be hit within reach). One TSV row per trace and variant.
 * Run: ./gradlew :replay:test --tests '*ReachStatsTest*' -Dreachstats=<dirs> -Dreachstats.out=<file>.
 */
class ReachStatsTest {

    /** name, trig mask, slack. */
    private static final Object[][] VARIANTS = {
            {"old", AttackGeometry.ALL_TRIG & ~(1 << AttackGeometry.TRIG_FAST) & ~(1 << AttackGeometry.TRIG_PRECISE), AttackGeometry.NUMERIC_SLACK},
            {"new", AttackGeometry.ALL_TRIG, AttackGeometry.REACH_SLACK},
            {"vanilla0", 1 << AttackGeometry.TRIG_VANILLA, 0.0D},
            {"fast0", 1 << AttackGeometry.TRIG_FAST, 0.0D},
            {"precise0", 1 << AttackGeometry.TRIG_PRECISE, 0.0D},
    };

    @Test
    @EnabledIfSystemProperty(named = "reachstats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("reachstats").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("reachstats.out", "reachstats.tsv"), "UTF-8")) {
            out.println("file\tvariant\tok\tmaxRay\tmaxPoint\treachA\treachB\thitboxA\thitboxB\tmaxRayExcess");
            try {
                for (File f : files) {
                    for (Object[] v : VARIANTS) {
                        AttackGeometry.trigModes = (Integer) v[1];
                        AttackGeometry.reachSlack = (Double) v[2];
                        try {
                            run(f, (String) v[0], out);
                        } catch (Exception e) {
                            out.println(f + "\t" + v[0] + "\tERROR " + e);
                        }
                    }
                    out.flush();
                }
            } finally {
                AttackGeometry.trigModes = AttackGeometry.ALL_TRIG;
                AttackGeometry.reachSlack = AttackGeometry.REACH_SLACK;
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

    private static void run(File file, String variant, PrintWriter out) throws Exception {
        int[] c = new int[5];
        double[] max = {0, 0, Double.NEGATIVE_INFINITY};
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener((p, r) -> {
                if (r.status != AttackResult.Status.OK || r.spectatorPossible) {
                    return;
                }
                c[0]++;
                if (r.minRayDistance != Double.POSITIVE_INFINITY) {
                    max[0] = Math.max(max[0], r.minRayDistance);
                    max[2] = Math.max(max[2], r.minRayDistance - r.reachLimit);
                    if (r.minRayDistance > r.reachLimit) {
                        c[1]++;
                    }
                }
                max[1] = Math.max(max[1], r.minPointDistance);
                if (r.minPointDistance > r.reachLimit) {
                    c[2]++;
                }
                if (r.requiredExpansion > 0) {
                    c[3]++;
                }
                if (r.reachExpansion > 0) {
                    c[4]++;
                }
            });
            reader.replay(ctx);
        }
        out.printf("%s\t%s\t%d\t%.6f\t%.6f\t%d\t%d\t%d\t%d\t%.6f%n", file.getName(), variant, c[0], max[0], max[1],
                c[1], c[2], c[3], c[4], max[2]);
    }
}
