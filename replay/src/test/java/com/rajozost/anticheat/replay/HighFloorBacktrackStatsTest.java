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
 * Opt-in research tool: BacktrackE's verdict on every attack of every trace under -Dhighfloor=<dir>, split by the
 * connection's floor, with one line per held-advantage hit. Run:
 * ./gradlew :replay:test --tests '*HighFloorBacktrackStatsTest*' -Dhighfloor=<dir> -Dhighfloor.out=<file>.
 */
class HighFloorBacktrackStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "highfloor", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String d : System.getProperty("highfloor").split(",")) {
            collect(new File(d), files);
        }
        Collections.sort(files);
        double margin = Double.parseDouble(System.getProperty("highfloor.margin", "0.05"));
        PlayerContext.highFloorWindowPerFloor = Double.parseDouble(System.getProperty("highfloor.factor", "0.5"));
        long warm = Long.getLong("highfloor.warmup", 0L);
        try (PrintWriter out = new PrintWriter(System.getProperty("highfloor.out", "highfloor.tsv"), "UTF-8")) {
            out.println("file\tok\tok_high\tmax_floor_ms\tadv_low\tadv_high");
            for (File f : files) {
                try {
                    run(f, margin, warm, out);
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

    private static void run(File file, double margin, long warm, PrintWriter out) throws Exception {
        long[] c = new long[5];
        long[] start = {-1};
        List<String> lines = new ArrayList<>();
        java.util.Map<Long, Long> slow = new java.util.HashMap<>();
        java.util.function.Consumer<PlayerContext> attach = ctx -> {
            ctx.addAttackListener((p, r) -> {
                if (start[0] < 0) {
                    start[0] = r.arrivalNanos;
                }
                if (r.status != AttackResult.Status.OK || r.floorNanos < 0) {
                    return;
                }
                boolean high = r.floorNanos > 80_000_000L;
                c[0]++;
                if (high) {
                    c[1]++;
                }
                c[2] = Math.max(c[2], r.floorNanos / 1_000_000L);
                if (r.minRayDistance <= r.reachLimit && r.freshRayDistance == r.freshRayDistance
                        && r.freshRayDistance - r.reachLimit > margin) {
                    c[high ? 4 : 3]++;
                    lines.add(String.format("#\t%s\t%.1f\tfloor=%.0f\theld=%.0f\twindow=%.0f\tray=%.3f\tfresh=%.3f",
                            file.getName(), (r.arrivalNanos - start[0]) / 1e9, r.floorNanos / 1e6, r.heldNanos / 1e6,
                            r.windowNanos / 1e6, r.minRayDistance, r.freshRayDistance));
                }
            });
            ctx.addTransactionListener((p, seq, rtt, nanos) -> slow.merge(Math.floorDiv(nanos, 1_000_000_000L), rtt, Math::max));
        };
        if (warm > 0) {
            LagWarmup.replay(() -> new BufferedInputStream(new FileInputStream(file)), warm, attach);
        } else {
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                TraceReader reader = new TraceReader(in);
                PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                attach.accept(ctx);
                reader.replay(ctx);
            }
        }
        {
            List<Long> v = new ArrayList<>(slow.values());
            v.sort(Collections.reverseOrder());
            long minR = v.isEmpty() ? 0 : Collections.min(v);
            if (!v.isEmpty()) {
                lines.add(String.format("=\t%s\tseconds=%d\tslowest-second p90=%.0f p95=%.0f p98=%.0f max=%.0f min=%.0f", file.getName(), v.size(),
                        v.get(v.size() / 10) / 1e6, v.get(v.size() / 20) / 1e6, v.get(v.size() / 50) / 1e6, v.get(0) / 1e6, minR / 1e6));
            }
        }
        out.printf("%s\t%d\t%d\t%d\t%d\t%d%n", file.getPath(), c[0], c[1], c[2], c[3], c[4]);
        for (String l : lines) {
            out.println(l);
        }
    }
}
