package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Replay simulator: every corpus trace and every synthetic pattern ({@link SimScenarios}) through every check, as
 * {@link CorpusTest#run} wires them, compared with the recorded flag counts in {@code simulator/baseline.tsv}.
 * <ul>
 *   <li>Legit and pending traces: a check raising more violations than the baseline is a new false flag, except in a
 *   family the trace was recorded with ({@code ~Family}, {@link CorpusTest#cheatFamily}) or whose cheat may have been
 *   on ({@code ?Family}, {@link CorpusTest#unknownFamily}).</li>
 *   <li>Cheat traces: a check that flagged in the baseline must still flag, with at least half as many violations
 *   (a lost or weakened detection), and where only one family's cheat was on ({@code ~Family}) more flags of another
 *   are false ones; a synthetic cheat must raise its expected checks and never one marked {@code -ID} (another family's).</li>
 *   <li>A synthetic legit pattern may not raise a single violation in any check it models, except a documented
 *   false positive it names ({@code known}).</li>
 * </ul>
 * Every other change (more flags on a cheat, fewer on legit) passes and shows in the report
 * ({@code build/simulator-report.md}, the CI job summary). After an intended change:
 * {@code ./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true} rewrites the baseline.
 */
class SimulatorTest {

    private static final String BASELINE = "simulator/baseline.tsv";
    private static final File BASELINE_SOURCE = new File("src/test/resources/" + BASELINE);
    private static final File REPORT = new File("build/simulator-report.md");
    /** Short form for the pull request comment: problems and every flag that moved against main's baseline. */
    private static final File PR_REPORT = new File("build/simulator-pr.md");
    /** Collected traces outside the corpus ({@code archive/archive.tsv}), replayed and held like corpus traces. */
    private static final String ARCHIVE = "archive/";

    /** One replayed trace: violations per check id. */
    static final class Result {
        final String name;
        final String label;
        final String expected;
        final String known;
        final boolean synthetic;
        final TreeMap<String, Integer> counts = new TreeMap<>();

        Result(String name, String label, String expected, String known, boolean synthetic) {
            this.name = name;
            this.known = known;
            this.label = label;
            this.expected = expected;
            this.synthetic = synthetic;
        }

        int count(String id) {
            Integer c = counts.get(id);
            return c == null ? 0 : c;
        }

        /** Its flags are right: {@link CorpusTest#cheatFor}. */
        boolean cheatFor(String id) {
            CheckType t = CheckType.byId(id);
            return t == null ? label.equals("cheat") : CorpusTest.cheatFor(label, expected, t);
        }

        /** Nobody knows whether this check's cheat was on ({@code ?Family}): its flags here prove nothing. */
        boolean unknownFor(String id) {
            CheckType t = CheckType.byId(id);
            return t != null && CorpusTest.unknownFamily(expected, t);
        }
    }

    @Test
    void simulator() throws IOException {
        long start = System.nanoTime();
        CheckConfig defaults = CorpusTest.withDisplace(CheckConfig.defaults());
        List<Result> results = new ArrayList<>();
        try (BufferedReader manifest = reader(CorpusTest.class.getResourceAsStream("/corpus/corpus.tsv"))) {
            String line;
            while ((line = manifest.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                results.add(replay(f[0], f[1], f[2], "-", null, defaults,
                        () -> CorpusTest.class.getResourceAsStream("/corpus/" + f[0])));
            }
        }
        try (BufferedReader manifest = reader(CorpusTest.class.getResourceAsStream("/archive/archive.tsv"))) {
            String line;
            while ((line = manifest.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                results.add(replay(ARCHIVE + f[0], f[1], f.length > 4 ? f[4] : "-", "-", null, defaults,
                        () -> CorpusTest.class.getResourceAsStream("/archive/" + f[0])));
            }
        }
        String dump = System.getProperty("simulator.dump");
        for (SimScenarios.Scenario s : SimScenarios.all()) {
            byte[] trace = s.trace();
            if (dump != null && s.name.matches(System.getProperty("simulator.dump.match", ".*"))) {
                java.nio.file.Files.createDirectories(java.nio.file.Paths.get(dump));
                java.nio.file.Files.write(java.nio.file.Paths.get(dump, s.name + ".actrace"), trace);
            }
            results.add(replay(s.name, s.label, s.expected, s.known, s.scope, s.protocol, defaults,
                    () -> new ByteArrayInputStream(trace)));
        }
        double seconds = (System.nanoTime() - start) / 1e9;

        if (Boolean.getBoolean("simulator.update")) {
            writeBaseline(results);
            System.out.println("simulator: baseline rewritten, " + results.size() + " traces -> "
                    + BASELINE_SOURCE.getAbsolutePath());
            return;
        }
        Map<String, TreeMap<String, Integer>> baseline = readBaseline();
        List<String> failures = new ArrayList<>();
        List<String[]> rows = new ArrayList<>();
        for (Result r : results) {
            TreeMap<String, Integer> base = baseline.remove(r.name);
            rows.add(judge(r, base, failures));
        }
        for (String stale : baseline.keySet()) {
            failures.add(stale + ": in the baseline, but no longer replayed (run with -Dsimulator.update=true)");
        }
        writeReport(results, rows, failures, seconds);
        String mainBaseline = System.getProperty("simulator.base");
        List<String> moved = mainBaseline == null ? null : againstMain(results, readBaseline(
                Files.newInputStream(new File(mainBaseline).toPath())));
        writePrReport(results.size(), failures, moved, seconds);
        System.out.println(String.format(Locale.ROOT, "simulator: %d traces in %.1f s, %d problems, report %s",
                results.size(), seconds, failures.size(), REPORT.getAbsolutePath()));
        if (!failures.isEmpty()) {
            fail("replay simulator:\n  " + String.join("\n  ", failures)
                    + "\nIntended? ./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true");
        }
    }

    @Test
    void aFamilyNobodyKnowsAboutProvesNothing() {
        for (boolean synthetic : new boolean[]{false, true}) {
            Result r = new Result("trace", "legit", "?AutoClicker", "-", synthetic);
            r.counts.put("AutoClickerH", 3);
            List<String> failures = new ArrayList<>();
            judge(r, new TreeMap<>(), failures);
            assertTrue(failures.isEmpty(), failures.toString());
            TreeMap<String, TreeMap<String, Integer>> main = new TreeMap<>();
            main.put("trace", new TreeMap<>());
            assertFalse(againstMain(Arrays.asList(r), main).get(0).startsWith("⚠️"));
            r.counts.put("ReachA", 1);
            judge(r, new TreeMap<>(), failures);
            assertFalse(failures.isEmpty());
            assertTrue(failures.stream().allMatch(f -> f.contains("ReachA")), failures.toString());
        }
    }

    /** One report row (trace, label, status, flags, change); adds any problem to {@code failures}. */
    static String[] judge(Result r, TreeMap<String, Integer> base, List<String> failures) {
        List<String> problems = new ArrayList<>();
        if (r.synthetic) {
            if (r.label.equals("legit")) {
                for (Map.Entry<String, Integer> e : r.counts.entrySet()) {
                    if (!Arrays.asList(r.known.split(",")).contains(e.getKey()) && !r.unknownFor(e.getKey())) {
                        problems.add("synthetic legit flagged " + e.getKey() + " " + e.getValue());
                    }
                }
            }
            if (r.label.equals("cheat")) {
                for (String id : r.expected.split(",")) {
                    if (id.equals("-")) {
                        continue;
                    }
                    if (id.startsWith("-")) {
                        // Another family's check: it may fail quietly, never report (CombatAttribution).
                        assertNotNull(CheckType.byId(id.substring(1)), r.name + ": unknown check " + id);
                        if (r.count(id.substring(1)) > 0) {
                            problems.add(id.substring(1) + " reported it, but the cheat is another family's");
                        }
                        continue;
                    }
                    assertNotNull(CheckType.byId(id), r.name + ": unknown check " + id);
                    if (r.count(id) == 0) {
                        problems.add(id + " no longer detects it");
                    }
                }
            }
        }
        StringBuilder change = new StringBuilder();
        if (base == null) {
            problems.add("not in the baseline (new trace? run with -Dsimulator.update=true)");
        } else {
            TreeMap<String, Integer> all = new TreeMap<>(base);
            r.counts.forEach(all::putIfAbsent);
            for (String id : all.keySet()) {
                int was = base.getOrDefault(id, 0);
                int now = r.count(id);
                if (was == now) {
                    continue;
                }
                change.append(change.length() == 0 ? "" : " ").append(id).append(' ').append(was).append("→")
                        .append(now);
                if (r.unknownFor(id)) {
                    continue;
                }
                if (!r.cheatFor(id) && now > was) {
                    problems.add(id + " new false flag: " + was + " → " + now);
                } else if (r.label.equals("cheat") && was > 0 && now == 0) {
                    problems.add(id + " lost the detection: " + was + " → 0");
                } else if (r.label.equals("cheat") && was > 0 && now * 2 < was) {
                    problems.add(id + " detection weakened: " + was + " → " + now);
                }
            }
        }
        for (String p : problems) {
            failures.add(r.name + " (" + r.label + "): " + p);
        }
        return new String[]{r.name + (r.synthetic ? " *" : ""), r.label, problems.isEmpty() ? "ok" : "FEJL",
                r.counts.isEmpty() ? "-" : flags(r.counts), change.length() == 0 ? "" : change.toString()};
    }

    /** {@code scope}: the families counted for a synthetic pattern, null for a real trace (every check). */
    static Result replay(String name, String label, String expected, String known, String[] scope,
                                 CheckConfig cfg, CorpusTest.IoSupplier source) throws IOException {
        return replay(name, label, expected, known, scope, Protocols.V1_8, cfg, source);
    }

    private static Result replay(String name, String label, String expected, String known, String[] scope, int protocol,
                                 CheckConfig cfg, CorpusTest.IoSupplier source) throws IOException {
        Result r = new Result(name, label, expected, known, scope != null);
        ConnectionEvents none = new NoOpConnectionEvents();
        CorpusTest.run("", name, source, label, expected, () -> cfg, new CorpusTest.Probe() {
            @Override
            public void onViolation(Violation v) {
                if (scope != null && !SimScenarios.inScope(v.check, scope)) {
                    return;
                }
                r.counts.merge(v.check.id(), 1, Integer::sum);
            }

            @Override
            public ConnectionEvents tap() {
                return none;
            }

            @Override
            public void attach(PlayerContext ctx) {
            }

            @Override
            public void summary(String line) {
            }

            @Override
            public int protocol() {
                return protocol;
            }
        });
        return r;
    }

    private static String flags(Map<String, Integer> counts) {
        StringBuilder b = new StringBuilder();
        counts.forEach((id, n) -> b.append(b.length() == 0 ? "" : " ").append(id).append(' ').append(n));
        return b.toString();
    }

    /**
     * Every trace whose flags differ from main's baseline (a PR that rewrote the baseline passes the test, so this is
     * where its accepted changes show). Lines that would have failed against main's baseline are marked.
     */
    static List<String> againstMain(List<Result> results, Map<String, TreeMap<String, Integer>> main) {
        List<String> out = new ArrayList<>();
        for (Result r : results) {
            TreeMap<String, Integer> base = main.remove(r.name);
            if (base == null) {
                out.add("➕ `" + r.name + "` (" + r.label + "): ny trace, " + (r.counts.isEmpty() ? "ingen flag"
                        : flags(r.counts)));
                continue;
            }
            TreeMap<String, Integer> all = new TreeMap<>(base);
            r.counts.forEach(all::putIfAbsent);
            StringBuilder change = new StringBuilder();
            boolean worse = false;
            for (String id : all.keySet()) {
                int was = base.getOrDefault(id, 0);
                int now = r.count(id);
                if (was == now) {
                    continue;
                }
                change.append(change.length() == 0 ? "" : ", ").append(id).append(' ').append(was).append(" → ")
                        .append(now);
                worse |= !r.unknownFor(id)
                        && (r.label.equals("cheat") && now * 2 < was || now > was && !r.cheatFor(id));
            }
            if (change.length() > 0) {
                out.add((worse ? "⚠️ " : "") + "`" + r.name + "` (" + r.label + "): " + change);
            }
        }
        if (!main.isEmpty()) {
            out.add("➖ " + main.size() + " traces fra main afspilles ikke længere under samme navn");
        }
        return out;
    }

    private static Map<String, TreeMap<String, Integer>> readBaseline() throws IOException {
        InputStream in = SimulatorTest.class.getResourceAsStream("/" + BASELINE);
        assertNotNull(in, BASELINE + " missing: run with -Dsimulator.update=true");
        return readBaseline(in);
    }

    static Map<String, TreeMap<String, Integer>> readBaseline(InputStream in) throws IOException {
        Map<String, TreeMap<String, Integer>> out = new TreeMap<>();
        try (BufferedReader r = reader(in)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                TreeMap<String, Integer> counts = new TreeMap<>();
                if (f.length > 2 && !f[2].equals("-")) {
                    for (String kv : f[2].split(" ")) {
                        int eq = kv.indexOf('=');
                        counts.put(kv.substring(0, eq), Integer.parseInt(kv.substring(eq + 1)));
                    }
                }
                out.put(f[0], counts);
            }
        }
        return out;
    }

    private static void writeBaseline(List<Result> results) throws IOException {
        BASELINE_SOURCE.getParentFile().mkdirs();
        try (PrintWriter w = new PrintWriter(BASELINE_SOURCE, "UTF-8")) {
            w.println("# Replay simulator baseline: violations per check for every corpus trace, archive trace and synthetic pattern");
            w.println("# (CheckConfig.defaults + KnockbackDisplace; synthetic: only the families they model).");
            w.println("# Written by SimulatorTest with -Dsimulator.update=true.");
            w.println("# trace\tlabel\tcheck=violations ...");
            for (Result r : results) {
                StringBuilder b = new StringBuilder();
                r.counts.forEach((id, n) -> b.append(b.length() == 0 ? "" : " ").append(id).append('=').append(n));
                w.println(r.name + "\t" + r.label + "\t" + (b.length() == 0 ? "-" : b));
            }
        }
    }

    private static void writeReport(List<Result> results, List<String[]> rows, List<String> failures, double seconds)
            throws IOException {
        REPORT.getParentFile().mkdirs();
        int legit = 0;
        int cheat = 0;
        int synthetic = 0;
        for (Result r : results) {
            legit += r.label.equals("cheat") ? 0 : 1;
            cheat += r.label.equals("cheat") ? 1 : 0;
            synthetic += r.synthetic ? 1 : 0;
        }
        StringBuilder md = new StringBuilder();
        md.append("## Replay-simulator\n\n");
        md.append(String.format(Locale.ROOT, "%d traces (%d syntetiske, mærket *): %d legit/pending, %d cheat. "
                + "%.1f s. %s\n\n", results.size(), synthetic, legit, cheat, seconds,
                failures.isEmpty() ? "**Ingen falske flag og ingen tabte detektioner.**"
                        : "**" + failures.size() + " problemer:**"));
        for (String f : failures) {
            md.append("- ").append(f).append('\n');
        }
        md.append("\n<details><summary>Flag pr. trace</summary>\n\n");
        md.append("| Trace | Label | Status | Flag (violations) | Ændring mod baseline |\n|---|---|---|---|---|\n");
        for (String[] row : rows) {
            md.append("| ").append(String.join(" | ", row)).append(" |\n");
        }
        md.append("\n</details>\n");
        Files.write(REPORT.toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void writePrReport(int traces, List<String> failures, List<String> moved, double seconds)
            throws IOException {
        StringBuilder md = new StringBuilder("<!-- simulator-report -->\n## Trace-regression\n\n");
        md.append(String.format(Locale.ROOT, "%d traces (corpus, arkiv og syntetiske) afspillet på %.1f s. ", traces,
                seconds));
        md.append(failures.isEmpty() ? "✅ Ingen nye falske flag og ingen tabte detektioner mod baselinen.\n"
                : "❌ **" + failures.size() + " problemer mod baselinen:**\n");
        for (String f : failures) {
            md.append("- ").append(f).append('\n');
        }
        if (moved != null) {
            md.append("\n### Flag ændret mod `main`\n\n");
            if (moved.isEmpty()) {
                md.append("Ingen: alle traces flagger præcis som på `main`.\n");
            } else {
                md.append("PR'en har opdateret baselinen. ⚠️ = ville være en fejl mod `main` (flere flag på legit/"
                        + "pending, tabt eller halveret detektion på cheat).\n\n");
                boolean fold = moved.size() > 15;
                md.append(fold ? "<details><summary>" + moved.size() + " traces</summary>\n\n" : "");
                for (String m : moved) {
                    md.append("- ").append(m).append('\n');
                }
                md.append(fold ? "\n</details>\n" : "");
            }
        }
        md.append("\nFuld tabel: job summary for buildet.\n");
        PR_REPORT.getParentFile().mkdirs();
        Files.write(PR_REPORT.toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static BufferedReader reader(InputStream in) {
        assertTrue(in != null);
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    }
}
