package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.InputRule;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Local measurement: every check per trace/attack: violations, confirmed, seconds to first violation and confirmation. */
@EnabledIfSystemProperty(named = "consolidation", matches = "true")
class ConsolidationTest {

    static final class Rec {
        long start = -1;
        long now;
        /** violations, confirmed, first ms, first confirmed ms */
        final TreeMap<String, long[]> by = new TreeMap<>();

        void tick(long nanos) {
            if (start < 0) start = nanos;
            now = nanos;
        }

        void add(Violation v) {
            long ms = start < 0 ? 0 : (now - start) / 1_000_000L;
            long[] r = by.computeIfAbsent(v.check.id(), k -> new long[]{0, 0, ms, -1});
            r[0]++;
            if (v.confirmed) {
                r[1]++;
                if (r[3] < 0) r[3] = ms;
            }
        }

        String text() {
            StringBuilder b = new StringBuilder();
            by.forEach((k, r) -> b.append(b.length() == 0 ? "" : " ").append(k).append('=').append(r[0]).append('/')
                    .append(r[1]).append('/').append(r[2]).append('/').append(r[3]));
            return b.length() == 0 ? "-" : b.toString();
        }
    }

    static Rec replay(String name, String label, String expected, String[] scope, CheckConfig cfg,
                      CorpusTest.IoSupplier src) throws IOException {
        Rec rec = new Rec();
        ConnectionEvents none = new NoOpConnectionEvents();
        CorpusTest.run("", name, src, label, expected, () -> cfg, new CorpusTest.Probe() {
            @Override public void onViolation(Violation v) {
                if (scope == null || SimScenarios.inScope(v.check, scope)) rec.add(v);
            }
            @Override public ConnectionEvents tap() { return none; }
            @Override public void attach(PlayerContext ctx) { ctx.addTickListener((p, n) -> rec.tick(n)); }
            @Override public void summary(String line) { }
        });
        return rec;
    }

    /**
     * PredictionA on a recorded trace. In a world inferred from where the player stood a miss may be the world's, so
     * there only its input rules count, which are exact on any world.
     */
    static void prediction(Rec rec, CheckConfig cfg, InputStream trace) throws IOException {
        TraceWorld world = new TraceWorld();
        PredictionChecks checks = new PredictionChecks(() -> cfg, v -> {
            if (world.recorded() || inputRule(v.detail)) rec.add(v);
        });
        try (InputStream in = new BufferedInputStream(trace)) {
            PredictionTraceTest.replay(in, checks, world, null, (p, n) -> rec.tick(n));
        }
    }

    private static boolean inputRule(String detail) {
        for (InputRule rule : InputRule.values()) {
            if (detail.startsWith(rule.cheat)) return true;
        }
        return false;
    }

    @Test
    void measure() throws Exception {
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        List<String> out = new ArrayList<>();
        for (String dir : new String[]{"corpus", "archive"}) {
            try (BufferedReader m = new BufferedReader(new InputStreamReader(
                    CorpusTest.class.getResourceAsStream("/" + dir + "/" + dir + ".tsv"), "UTF-8"))) {
                String line;
                while ((line = m.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    String[] f = line.split("\t");
                    String exp = dir.equals("corpus") ? f[2] : "-";
                    Rec r = replay(f[0], f[1], exp, null, cfg,
                            () -> CorpusTest.class.getResourceAsStream("/" + dir + "/" + f[0]));
                    prediction(r, cfg, CorpusTest.class.getResourceAsStream("/" + dir + "/" + f[0]));
                    out.add(dir + "\t" + f[0] + "\t" + f[1] + "\t" + exp + "\t" + r.text());
                }
            }
        }
        for (SimScenarios.Scenario s : SimScenarios.all()) {
            byte[] t = s.trace();
            Rec r = replay(s.name, s.label, s.expected, s.scope, cfg, () -> new ByteArrayInputStream(t));
            out.add("sim\t" + s.name + "\t" + s.label + "\t" + s.expected + "\t" + r.text());
        }
        write("traces.tsv", out);
    }

    /**
     * PredictionA on the recorded traces without blocks, on a flat floor ({@link TraceWorld#flat}): the ticks with a hit
     * it failed and the other ones. The world is wrong at walls and steps, for both alike, so what a cheat does in its
     * hits (KeepSprint) shows in the difference.
     */
    @Test
    void flat() throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        Pattern sent = Pattern.compile("sent (\\S+ \\S+ \\S+),");
        List<String> out = new ArrayList<>();
        try (BufferedReader m = new BufferedReader(new InputStreamReader(
                CorpusTest.class.getResourceAsStream("/corpus/corpus.tsv"), "UTF-8"))) {
            String line;
            while ((line = m.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] f = line.split("\t");
                Set<String> hits = new HashSet<>();
                long[] n = new long[4];
                boolean[] hit = {false};
                TraceWorld world = new TraceWorld();
                world.flat();
                PredictionChecks checks = new PredictionChecks(() -> cfg, v -> {
                    Matcher at = sent.matcher(v.detail);
                    boolean kept = v.detail.startsWith(InputRule.HIT.cheat);
                    n[kept || at.find() && hits.contains(at.group(1)) ? 1 : 3]++;
                });
                try (InputStream in = new BufferedInputStream(CorpusTest.class.getResourceAsStream("/corpus/" + f[0]))) {
                    PredictionTraceTest.replay(in, checks, world, (p, r) -> hit[0] = true, (p, nanos) -> {
                        n[hit[0] ? 0 : 2]++;
                        if (hit[0]) {
                            hits.add(String.format("%.4f %.4f %.4f", p.self().x(), p.self().y(), p.self().z()));
                        }
                        hit[0] = false;
                    });
                }
                if (!world.recorded() && checks.judged() > 0) {
                    out.add(f[0] + "\t" + f[1] + "\thits " + n[1] + "/" + n[0] + "\tothers " + n[3] + "/" + n[2]);
                }
            }
        }
        write("flat.tsv", out);
    }

    @Test
    void attacks() throws Exception {
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<List<String>>> jobs = new ArrayList<>();
        for (RedTeam.Attack a : RedTeam.all()) {
            jobs.add(pool.submit(() -> attack(a, cfg)));
        }
        List<String> rt = new ArrayList<>();
        for (Future<List<String>> j : jobs) {
            try { rt.addAll(j.get()); } catch (Exception e) { rt.add("ERR\t" + e); }
        }
        pool.shutdown();
        write("attacks.tsv", rt);
    }

    private static List<String> attack(RedTeam.Attack a, CheckConfig cfg) throws IOException {
        List<String> out = new ArrayList<>();
        double[] top = RedTeam.maxPoint(a);
        for (double f : new double[]{0, 0.125, 0.25, 0.5, 1}) {
            double[] x = new double[top.length];
            for (int i = 0; i < x.length; i++) x[i] = a.params[i].clamp(a.vanilla[i] + (top[i] - a.vanilla[i]) * f);
            for (int s = 0; s < Math.min(3, a.seeds.length); s++) {
                long seed = a.seeds[s];
                byte[] trace = RedTeam.trace(a.id, o -> a.generator.write(x, seed, o));
                Rec r;
                if (a.modern) {
                    r = new Rec();
                    for (Map.Entry<String, Integer> e : ModernClientReplay.flags(cfg, a.scope, trace).entrySet()) {
                        r.by.put(e.getKey(), new long[]{e.getValue(), 0, -1, -1});
                    }
                } else {
                    r = replay(a.id, "cheat", "-", a.scope, cfg, () -> new ByteArrayInputStream(trace));
                    if (a.prediction) {
                        RedTeam.REC.set(r);
                        new RedTeam(cfg, 1).predictionFlags(a, x, seed, new TreeMap<>());
                        RedTeam.REC.remove();
                    }
                }
                out.add(a.id + "\t" + f + "\t" + a.describe(x) + "\t" + seed + "\t" + (a.floor ? "floor" : "-")
                        + (a.falsePositive ? "fp" : "") + "\t" + r.text());
            }
        }
        System.out.println("done " + a.id);
        return out;
    }

    private static void write(String name, List<String> lines) throws IOException {
        java.io.File d = new java.io.File("build/consolidation");
        d.mkdirs();
        try (PrintWriter w = new PrintWriter(new java.io.File(d, name), "UTF-8")) {
            lines.forEach(w::println);
        }
    }
}
