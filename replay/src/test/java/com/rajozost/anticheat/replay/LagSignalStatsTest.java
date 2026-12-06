package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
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
 * Opt-in research tool: every failure of the lag families (Backtrack, FakeLag, Blink, PingSpoof) in every trace under
 * -Dlagsignal=<dirs>, with its trace time. Run:
 * ./gradlew :replay:test --tests '*LagSignalStatsTest*' -Dlagsignal=<dir,dir> -Dlagsignal.out=<file>.
 */
class LagSignalStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "lagsignal", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String d : System.getProperty("lagsignal").split(",")) {
            collect(new File(d), files);
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("lagsignal.out", "lagsignal.tsv"), "UTF-8")) {
            for (File f : files) {
                try {
                    run(f, out);
                } catch (Exception e) {
                    out.println("!\t" + f + "\tERROR " + e);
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
        long[] now = {0, -1};
        out.println("F\t" + file.getPath());
        ViolationSink[] score = new ViolationSink[1];
        ViolationSink log = v -> {
            String fam = v.check.family();
            if (fam.equals("Backtrack") || fam.equals("FakeLag") || fam.equals("Blink") || fam.equals("PingSpoof")
                    || fam.equals("LagScore")) {
                out.printf("V\t%.2f\t%s\t%s\t%.2f\t%.3f%n", (now[0] - now[1]) / 1e9, v.check.id(), v.confirmed ? "C" : "-",
                        v.buffer, v.magnitude);
            }
            if (score[0] != null) {
                score[0].onViolation(v);
            }
        };
        long warm = Long.getLong("lagsignal.warmup", 0L);
        java.util.function.Consumer<PlayerContext> attach = ctx -> {
            ctx.addTickListener((p, nanos) -> {
                now[0] = nanos;
                if (now[1] < 0) {
                    now[1] = nanos;
                }
            });
            com.rajozost.anticheat.core.check.lagscore.LagScoreChecks lagScore =
                    new com.rajozost.anticheat.core.check.lagscore.LagScoreChecks(CheckConfig::defaults, log, ctx);
            score[0] = lagScore;
            ctx.addTickListener(lagScore);
            ViolationSink sink = log;
            CombatChecks combat = new CombatChecks(CheckConfig::defaults, sink);
            LagChecks lag = new LagChecks(CheckConfig::defaults, sink);
            PingSpoofChecks ping = new PingSpoofChecks(CheckConfig::defaults, sink);
            ctx.addAttackListener(combat);
            ctx.addAttackListener(new HitValidator(CheckConfig::defaults));
            ctx.addAttackListener(lag);
            ctx.addTickListener(lag);
            ctx.addTransactionListener(lag);
            ctx.addKeepAliveListener(lag);
            ctx.addMotionListener(lag);
            ctx.addKeepAliveListener(ping);
            ctx.addTransactionListener(ping);
            ctx.addTickListener(ping);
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
        out.printf("E\t%.2f%n", (now[0] - now[1]) / 1e9);
    }
}
