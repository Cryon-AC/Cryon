package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Opt-in margin audit (not in CI): how far every check's configurable {@code margin} could move towards strict before
 * a legit or pending trace (corpus, archive, simulator patterns) gets a failure it does not get at the default, and
 * what that buys on the cheat traces. {@code CorpusTest} holds every legit trace at 0 failures, so a margin that is
 * too tight cannot exist in the corpus; this shows the opposite, margins looser than the evidence needs.
 * <ol>
 *   <li>Sweep: every margin halved and doubled at once, to find each margin's strict direction (the one with more
 *   failures over all traces).</li>
 *   <li>Edge: one check at a time (the others at their defaults, so adaptive strictness from other families does not
 *   leak in). Every trace that can count the check is replayed at the strictest value; the bisection between it and the
 *   default for the strictest margin with no new legit/pending failure then replays only the legit/pending traces that
 *   failed at the last dirty value (a trace clean at one value is clean at every looser one), and the cheat traces at
 *   the edge.</li>
 * </ol>
 * {@code ./gradlew :replay:test --tests '*MarginAuditTest*' -Dmargins.audit=true [-Dmargins.audit.match=<regex on the
 * check id>]} writes {@code replay/build/margin-audit.md} and {@code .tsv}. The edge is the corpus's edge, not a
 * proposal: a released default moves only with headroom left above it.
 */
@EnabledIfSystemProperty(named = "margins.audit", matches = ".+")
class MarginAuditTest {

    private static final double[] SWEEP = {0.5D, 2.0D};
    private static final int BISECT = 6;
    private static final File OUT = new File(System.getProperty("margins.audit.out", "build/margin-audit") + ".md");
    private static final File TSV = new File(System.getProperty("margins.audit.out", "build/margin-audit") + ".tsv");

    private static final class Trace {
        final String name;
        final String label;
        final String expected;
        final String known;
        final String[] scope;
        final byte[] bytes;

        Trace(String name, String label, String expected, String known, String[] scope, byte[] bytes) {
            this.name = name;
            this.label = label;
            this.expected = expected;
            this.known = known;
            this.scope = scope;
            this.bytes = bytes;
        }
    }

    /** Failures of one check over a run. */
    private static final class Score {
        /** Failures on legit/pending traces above the default run (new false flags). */
        int newLegit;
        /** The legit/pending trace with the most new failures. */
        String worst = "-";
        int worstCount;
        int cheat;
        int cheatTraces;
        int all;
    }

    @Test
    void audit() throws Exception {
        long start = System.nanoTime();
        List<Trace> traces = load();
        String match = System.getProperty("margins.audit.match", ".*");
        CheckConfig base = CorpusTest.withDisplace(CheckConfig.defaults());
        ExecutorService pool = Executors.newFixedThreadPool(Integer.getInteger("margins.audit.threads", 1));
        try {
            List<SimulatorTest.Result> def = run(pool, base, traces);
            // Parallel replay must give exactly the recorded baseline, or the audit measures nothing.
            Map<String, TreeMap<String, Integer>> baseline = SimulatorTest.readBaseline(
                    CorpusTest.class.getResourceAsStream("/simulator/baseline.tsv"));
            for (SimulatorTest.Result r : def) {
                // Patterns outside the baseline (extra human seeds, -Dsimulator.humanSeeds) have no recorded counts.
                if (baseline.containsKey(r.name)) {
                    assertEquals(baseline.get(r.name), r.counts, r.name + ": parallel replay differs from the baseline");
                }
            }
            // -Dmargins.audit.shard=i/n: every n-th audited check from i, to split the run over n JVMs.
            String[] shard = System.getProperty("margins.audit.shard", "0/1").split("/");
            int shardIndex = Integer.parseInt(shard[0]);
            int shards = Integer.parseInt(shard[1]);
            List<CheckType> audited = new ArrayList<>();
            int n = 0;
            for (CheckType t : CheckType.values()) {
                CheckSettings s = base.get(t);
                if (s.enabled && s.margin != 0.0D && t.id().matches(match) && n++ % shards == shardIndex) {
                    audited.add(t);
                }
            }
            // 1. Sweep.
            Map<CheckType, Score[]> sweep = new TreeMap<>();
            for (CheckType t : audited) {
                sweep.put(t, new Score[SWEEP.length]);
            }
            for (int i = 0; i < SWEEP.length; i++) {
                CheckConfig c = base;
                for (CheckType t : audited) {
                    c = c.with(t, margin(base.get(t), base.get(t).margin * SWEEP[i]));
                }
                List<SimulatorTest.Result> res = run(pool, c, traces);
                for (CheckType t : audited) {
                    sweep.get(t)[i] = score(t, res, def);
                }
            }
            // 2. Edge, one check at a time.
            List<String[]> rows = new ArrayList<>();
            for (CheckType t : audited) {
                CheckSettings s = base.get(t);
                Score[] sw = sweep.get(t);
                int lo = index(0.5D);
                int hi = index(2.0D);
                Score d = score(t, def, def);
                String dir;
                boolean smallerStricter;
                if (sw[lo].all > sw[hi].all) {
                    dir = "smaller";
                    smallerStricter = true;
                } else if (sw[hi].all > sw[lo].all) {
                    dir = "larger";
                    smallerStricter = false;
                } else {
                    rows.add(new String[]{t.id(), num(s.margin), "none", "-", "-", d.cheat + "/" + d.cheatTraces,
                            "-", "-", "no effect on any trace between 0.5x and 2x"});
                    continue;
                }
                double strictest = s.margin * (smallerStricter ? 0.0D : 4.0D);
                double clean = s.margin;
                Score cleanScore = d;
                Score dirty = null;
                double dirtyAt = Double.NaN;
                List<Integer> judged = new ArrayList<>();
                for (int i = 0; i < traces.size(); i++) {
                    String[] scope = traces.get(i).scope;
                    if ((scope == null || SimScenarios.inScope(t, scope)) && !def.get(i).unknownFor(t.id())) {
                        judged.add(i);
                    }
                }
                List<SimulatorTest.Result> strict = run(pool, base.with(t, margin(s, strictest)), traces, judged, def);
                Score extreme = score(t, strict, def);
                List<Integer> legit = new ArrayList<>();
                List<Integer> cheat = new ArrayList<>();
                for (int i : judged) {
                    if (def.get(i).cheatFor(t.id())) {
                        if (strict.get(i).count(t.id()) > 0) {
                            cheat.add(i);
                        }
                    } else if (strict.get(i).count(t.id()) > def.get(i).count(t.id())) {
                        legit.add(i);
                    }
                }
                if (extreme.newLegit == 0) {
                    clean = strictest;
                    cleanScore = extreme;
                } else {
                    dirty = extreme;
                    dirtyAt = strictest;
                    double a = s.margin;
                    double b = strictest;
                    for (int k = 0; k < BISECT; k++) {
                        double m = (a + b) / 2.0D;
                        List<SimulatorTest.Result> res = run(pool, base.with(t, margin(s, m)), traces, legit, def);
                        Score sc = score(t, res, def);
                        if (sc.newLegit == 0) {
                            a = m;
                            clean = m;
                        } else {
                            b = m;
                            dirty = sc;
                            dirtyAt = m;
                            legit.removeIf(i -> res.get(i).count(t.id()) <= def.get(i).count(t.id()));
                        }
                    }
                    cleanScore = score(t, run(pool, base.with(t, margin(s, clean)), traces, cheat, def), def);
                }
                double headroom = Math.abs(s.margin - clean) / Math.abs(s.margin) * 100.0D;
                rows.add(new String[]{t.id(), num(s.margin), dir, num(clean),
                        String.format(Locale.ROOT, "%.0f%%", headroom),
                        d.cheat + "/" + d.cheatTraces, cleanScore.cheat + "/" + cleanScore.cheatTraces,
                        dirty == null ? "-" : num(dirtyAt),
                        dirty == null ? "clean at the extreme" : dirty.newLegit + " new on " + dirty.worst
                                + " (" + dirty.worstCount + ")"});
                System.out.println("margin audit: " + String.join(" | ", rows.get(rows.size() - 1)));
            }
            write(rows, traces.size(), (System.nanoTime() - start) / 1e9);
        } finally {
            pool.shutdownNow();
        }
    }

    private static int index(double f) {
        for (int i = 0; i < SWEEP.length; i++) {
            if (SWEEP[i] == f) {
                return i;
            }
        }
        throw new IllegalArgumentException("factor " + f);
    }

    private static CheckSettings margin(CheckSettings s, double margin) {
        return new CheckSettings(s.enabled, s.alerts, s.threshold, s.decay, margin);
    }

    private static Score score(CheckType t, List<SimulatorTest.Result> res, List<SimulatorTest.Result> def) {
        Score s = new Score();
        String id = t.id();
        for (int i = 0; i < res.size(); i++) {
            SimulatorTest.Result r = res.get(i);
            if (r.unknownFor(id)) {
                continue;
            }
            int c = r.count(id);
            s.all += c;
            if (r.cheatFor(id)) {
                s.cheat += c;
                if (c > 0) {
                    s.cheatTraces++;
                }
            } else {
                int more = c - def.get(i).count(id);
                if (more > 0) {
                    s.newLegit += more;
                    if (more > s.worstCount) {
                        s.worstCount = more;
                        s.worst = r.name;
                    }
                }
            }
        }
        return s;
    }

    private static List<SimulatorTest.Result> run(ExecutorService pool, CheckConfig cfg, List<Trace> traces)
            throws Exception {
        List<Integer> every = new ArrayList<>();
        for (int i = 0; i < traces.size(); i++) {
            every.add(i);
        }
        return run(pool, cfg, traces, every, null);
    }

    /** Replays the traces at {@code indices}; the others keep their result from {@code rest}. */
    private static List<SimulatorTest.Result> run(ExecutorService pool, CheckConfig cfg, List<Trace> traces,
            List<Integer> indices, List<SimulatorTest.Result> rest) throws Exception {
        long t0 = System.nanoTime();
        List<Future<SimulatorTest.Result>> futures = new ArrayList<>();
        for (int i : indices) {
            Trace t = traces.get(i);
            futures.add(pool.submit(() -> SimulatorTest.replay(t.name, t.label, t.expected, t.known, t.scope, cfg,
                    () -> new ByteArrayInputStream(t.bytes))));
        }
        List<SimulatorTest.Result> out = rest == null ? new ArrayList<>() : new ArrayList<>(rest);
        for (int k = 0; k < futures.size(); k++) {
            SimulatorTest.Result r = futures.get(k).get();
            if (rest == null) {
                out.add(r);
            } else {
                out.set(indices.get(k), r);
            }
        }
        System.out.println(String.format(Locale.ROOT, "margin audit: %d traces, %.1f s", indices.size(),
                (System.nanoTime() - t0) / 1e9));
        return out;
    }

    private static List<Trace> load() throws IOException {
        List<Trace> out = new ArrayList<>();
        for (String[] f : manifest("/corpus/corpus.tsv")) {
            out.add(new Trace(f[0], f[1], f[2], "-", null, bytes("/corpus/" + f[0])));
        }
        for (String[] f : manifest("/archive/archive.tsv")) {
            out.add(new Trace("archive/" + f[0], f[1], f.length > 4 ? f[4] : "-", "-", null, bytes("/archive/" + f[0])));
        }
        for (SimScenarios.Scenario s : SimScenarios.all()) {
            if (s.protocol != Protocols.V1_8) {
                continue; // replayed as a 1.8 client here
            }
            out.add(new Trace(s.name, s.label, s.expected, s.known, s.scope, s.trace()));
        }
        return out;
    }

    private static List<String[]> manifest(String resource) throws IOException {
        List<String[]> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                CorpusTest.class.getResourceAsStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    out.add(line.split("\t"));
                }
            }
        }
        return out;
    }

    private static byte[] bytes(String resource) throws IOException {
        try (InputStream in = CorpusTest.class.getResourceAsStream(resource)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            return b.toByteArray();
        }
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.4g", v);
    }

    private static void write(List<String[]> rows, int traces, double seconds) throws IOException {
        OUT.getParentFile().mkdirs();
        String[] head = {"check", "default", "stricter", "edge", "headroom", "cheat default (fail/traces)",
                "cheat at edge", "first dirty", "first new legit/pending failures"};
        try (PrintWriter md = new PrintWriter(OUT, "UTF-8"); PrintWriter tsv = new PrintWriter(TSV, "UTF-8")) {
            md.println("## Margin audit");
            md.println();
            md.println(String.format(Locale.ROOT, "%d traces (corpus, archive, simulator patterns), %.0f s. "
                    + "edge = strictest margin with no new legit/pending failure, one check changed at a time.",
                    traces, seconds));
            md.println();
            md.println("| " + String.join(" | ", head) + " |");
            StringBuilder sep = new StringBuilder("|");
            for (int i = 0; i < head.length; i++) {
                sep.append("---|");
            }
            md.println(sep);
            tsv.println(String.join("\t", head));
            for (String[] r : rows) {
                md.println("| " + String.join(" | ", r) + " |");
                tsv.println(String.join("\t", r));
            }
        }
        System.out.println("margin audit: " + rows.size() + " checks -> " + OUT.getAbsolutePath());
    }
}
