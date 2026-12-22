package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Opt-in: what each of a few aim checks adds over all the others (#381, AimO against AimP). Run with
 * {@code ./gradlew :replay:test --tests '*AimOverlapTest*' -Daimoverlap=AimO,AimP [-Daimoverlap.match=aim-.*]
 * [-Daimoverlap.budget=150] [-Daimoverlap.threads=<cores>] [-Daimoverlap.out=build/aim-overlap.md]}.
 * <ul>
 *   <li>Traces: every simulator trace (corpus, archive, synthetic) that one of the checks raised, with what the other
 *       checks in {@link RedTeam#AIM_SCOPE} raised on it, and each check's total on legit traces.</li>
 *   <li>Red team: each aim attack ({@code -Daimoverlap.match} on the id) with every check on, with one of them off,
 *       and with all of them off. A check adds detection where the hole grows without it.</li>
 * </ul>
 * A check named here that this build does not have is reported and left out.
 */
class AimOverlapTest {

    @Test
    @EnabledIfSystemProperty(named = "aimoverlap", matches = ".+")
    void overlap() throws Exception {
        List<CheckType> checks = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String id : System.getProperty("aimoverlap").split(",")) {
            CheckType t = CheckType.byId(id.trim());
            if (t == null) {
                missing.add(id.trim());
            } else {
                checks.add(t);
            }
        }
        String match = System.getProperty("aimoverlap.match", "aim-.*");
        int budget = Integer.getInteger("aimoverlap.budget", 150);
        File out = new File(System.getProperty("aimoverlap.out", "build/aim-overlap.md"));
        CheckConfig all = CorpusTest.withDisplace(CheckConfig.defaults());

        StringBuilder report = new StringBuilder();
        report.append("# Aim overlap: ").append(names(checks)).append("\n\n");
        if (!missing.isEmpty()) {
            report.append("Not in this build: ").append(String.join(", ", missing)).append("\n\n");
        }
        long start = System.nanoTime();
        traces(checks, all, report);
        double traceSeconds = (System.nanoTime() - start) / 1e9;
        start = System.nanoTime();
        redTeam(checks, all, match, budget, report);
        report.append(String.format(Locale.ROOT, "\nTraces %.1f s, red team %.1f s.%n", traceSeconds,
                (System.nanoTime() - start) / 1e9));
        File parent = out.getAbsoluteFile().getParentFile();
        assertNotNull(parent);
        parent.mkdirs();
        try (PrintWriter w = new PrintWriter(out, "UTF-8")) {
            w.print(report);
        }
        System.out.println(report);
        System.out.println("aimoverlap: report " + out.getAbsolutePath());
    }

    // ---- traces ---------------------------------------------------------------------------------------------------

    private static void traces(List<CheckType> checks, CheckConfig cfg, StringBuilder report) throws IOException {
        List<SimulatorTest.Result> results = new ArrayList<>();
        for (String[] f : manifest("/corpus/corpus.tsv")) {
            results.add(SimulatorTest.replay(f[0], f[1], f[2], "-", null, cfg,
                    () -> CorpusTest.class.getResourceAsStream("/corpus/" + f[0])));
        }
        for (String[] f : manifest("/archive/archive.tsv")) {
            results.add(SimulatorTest.replay("archive/" + f[0], f[1], "-", "-", null, cfg,
                    () -> CorpusTest.class.getResourceAsStream("/archive/" + f[0])));
        }
        for (SimScenarios.Scenario s : SimScenarios.all()) {
            byte[] trace = s.trace();
            results.add(SimulatorTest.replay(s.name, s.label, s.expected, s.known, s.scope, cfg,
                    () -> new ByteArrayInputStream(trace)));
        }
        Map<CheckType, int[]> legit = new LinkedHashMap<>();
        for (CheckType t : checks) {
            legit.put(t, new int[2]);
        }
        report.append("## Traces\n\n").append(results.size()).append(" simulator traces replayed.\n\n");
        report.append("| trace | label |");
        for (CheckType t : checks) {
            report.append(' ').append(t.id()).append(" |");
        }
        report.append(" other aim-scope flags |\n|---|---|");
        for (int i = 0; i < checks.size(); i++) {
            report.append("---|");
        }
        report.append("---|\n");
        int rows = 0;
        for (SimulatorTest.Result r : results) {
            boolean any = false;
            for (CheckType t : checks) {
                int n = r.count(t.id());
                if (n > 0) {
                    any = true;
                    if (r.label.equals("legit")) {
                        legit.get(t)[0] += n;
                        legit.get(t)[1]++;
                    }
                }
            }
            if (!any) {
                continue;
            }
            rows++;
            report.append("| ").append(r.name).append(" | ").append(r.label).append(" |");
            for (CheckType t : checks) {
                report.append(' ').append(r.count(t.id())).append(" |");
            }
            TreeMap<String, Integer> other = new TreeMap<>();
            r.counts.forEach((id, n) -> {
                CheckType t = CheckType.byId(id);
                if (t != null && !checks.contains(t) && SimScenarios.inScope(t, RedTeam.AIM_SCOPE)) {
                    other.put(id, n);
                }
            });
            report.append(' ').append(other.isEmpty() ? "-" : RedTeam.flags(other)).append(" |\n");
        }
        if (rows == 0) {
            report.append("| (none) | | ");
            for (int i = 0; i < checks.size(); i++) {
                report.append(" |");
            }
            report.append(" |\n");
        }
        report.append('\n');
        for (Map.Entry<CheckType, int[]> e : legit.entrySet()) {
            report.append(String.format(Locale.ROOT, "- %s on legit traces: %d flags on %d traces%n",
                    e.getKey().id(), e.getValue()[0], e.getValue()[1]));
        }
        report.append('\n');
    }

    private static List<String[]> manifest(String resource) throws IOException {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                CorpusTest.class.getResourceAsStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    rows.add(line.split("\t"));
                }
            }
        }
        return rows;
    }

    // ---- red team -------------------------------------------------------------------------------------------------

    private static void redTeam(List<CheckType> checks, CheckConfig all, String match, int budget,
                                StringBuilder report) throws IOException {
        List<RedTeam.Attack> attacks = new ArrayList<>();
        for (RedTeam.Attack a : RedTeam.all()) {
            if (a.id.matches(match)) {
                attacks.add(a);
            }
        }
        // Columns: every check on, each one off, all of them off.
        List<String> labels = new ArrayList<>();
        List<CheckConfig> configs = new ArrayList<>();
        labels.add("all on");
        configs.add(all);
        for (CheckType t : checks) {
            labels.add("without " + t.id());
            configs.add(all.with(t, all.get(t).withEnabled(false)));
        }
        if (checks.size() > 1) {
            CheckConfig none = all;
            for (CheckType t : checks) {
                none = none.with(t, none.get(t).withEnabled(false));
            }
            labels.add("without " + names(checks));
            configs.add(none);
        }
        int threads = Integer.getInteger("aimoverlap.threads", Runtime.getRuntime().availableProcessors());
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        RedTeam.Hole[][] holes = new RedTeam.Hole[attacks.size()][configs.size()];
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < attacks.size(); i++) {
                for (int c = 0; c < configs.size(); c++) {
                    int ai = i;
                    int ci = c;
                    jobs.add(pool.submit(() -> {
                        holes[ai][ci] = new RedTeam(configs.get(ci), budget).search(attacks.get(ai));
                        System.out.println(String.format(Locale.ROOT, "aimoverlap %-28s %-22s %s",
                                attacks.get(ai).id, labels.get(ci), cell(holes[ai][ci])));
                        return null;
                    }));
                }
            }
            for (Future<?> f : jobs) {
                f.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (ExecutionException e) {
            throw new IOException("aim overlap search failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }
        report.append("## Red team\n\nThe largest advantage no check flagged (\"≥\": the whole range passed), "
                + "then the nearest caught setting and what caught it. Budget ").append(budget)
                .append(" evaluations per search.\n\n| attack |");
        for (String l : labels) {
            report.append(' ').append(l).append(" |");
        }
        report.append("\n|---|");
        for (int c = 0; c < labels.size(); c++) {
            report.append("---|");
        }
        report.append('\n');
        for (int i = 0; i < attacks.size(); i++) {
            report.append("| ").append(attacks.get(i).id).append(" |");
            for (int c = 0; c < configs.size(); c++) {
                report.append(' ').append(cell(holes[i][c])).append(" |");
            }
            report.append('\n');
        }
        for (int c = 0; c < configs.size(); c++) {
            report.append("\nBest settings, ").append(labels.get(c)).append(":\n\n");
            for (int i = 0; i < attacks.size(); i++) {
                RedTeam.Hole h = holes[i][c];
                if (h.best != null) {
                    report.append("- ").append(attacks.get(i).id).append(": ").append(h.attack.describe(h.best.x))
                            .append(", ").append(h.confirmPassed).append('/').append(h.confirmSeeds)
                            .append(" new seeds clean\n");
                }
            }
        }
    }

    private static String cell(RedTeam.Hole h) {
        if (!h.vanilla.passed()) {
            return "vanilla flags " + RedTeam.flags(h.vanilla.flags);
        }
        StringBuilder b = new StringBuilder();
        b.append(h.open() ? "≥ " : "").append(RedTeamTest.num(h.advantage()));
        if (h.caughtAbove != null) {
            b.append(" (").append(RedTeamTest.num(h.caughtAbove.advantage)).append(": ")
                    .append(RedTeam.flags(h.caughtAbove.flags)).append(')');
        }
        return b.toString();
    }

    private static String names(List<CheckType> checks) {
        StringBuilder b = new StringBuilder();
        for (CheckType t : checks) {
            b.append(b.length() == 0 ? "" : ", ").append(t.id());
        }
        return b.toString();
    }
}
