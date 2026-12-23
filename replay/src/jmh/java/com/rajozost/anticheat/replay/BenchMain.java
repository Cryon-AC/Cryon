package com.rajozost.anticheat.replay;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Runs the JMH benchmarks with the allocation profiler and writes {@code build/jmh-results.txt}: for
 * {@link ReplayBench} ns and bytes per client tick (an op is a whole trace set), for the rest ns and bytes per op.
 * Arguments are JMH's own ({@code ReplayBench -p family=Wall,Prediction -wi 1 -i 3}).
 *
 * <p>Budget ({@code -Dbudget=check} or {@code update}, task {@code :replay:jmhBudget}): the hot paths in
 * {@link #BUDGET} against stored values per Java major version; {@link JmhBudget} says what fails. Times are only
 * comparable on one machine (between two GitHub runners even the ratios of the same code's rows differed by up to 39 %),
 * so they are only stored in, and judged against, a file given with {@code -Dbudget.file}: CI measures the base commit
 * into one first, in the same job. A run over its time budget is measured once more, and a time fails only if it is over
 * both times. The committed {@code src/jmh/resources/jmh-budget.properties}, used without that file, holds allocation and
 * work; times are then only reported, as is a Java version or benchmark without a value. {@code update} writes the
 * measured values for the running Java version.
 *
 * <p>Allocation is measured in separate forks with escape analysis off ({@link #ALLOC_JVM_ARGS}): with it on, what C2
 * scalar-replaces depends on compile order, and {@code family=all} measured 369-434 B per tick between runs of the same
 * code on one machine; with it off, the figure is every allocation the code makes and identical to the tenth of a byte
 * across runs and CPU counts.
 *
 * <p>A run whose own error (JMH's 99.9 % interval) is above 10 % cannot tell 10 % apart, so its error is allowed on top:
 * C2 compiles {@code ModernMovementBench}'s tick to 31 or 39 us, by fork, and a base that got one of each failed a head
 * that had not touched it. Every other benchmark's error is 1-5 % on CI, so its limit stays 10 %. Two forks that both
 * compile to the slower code have a small error and still miss the budget by 19 % (run 506: base and head with the same
 * plugin code; 14.7 and 21.6 us per tick in the base's own two forks). So {@code ModernMovementBench} is judged by its
 * work, the one-tick simulations {@code MovementPredictor} runs per packet (exact, the same on every machine), within
 * 10 %, and its time only within 50 %.
 */
public final class BenchMain {

    /** JVM flags of the allocation forks: every allocation the code makes counts, whatever C2 would remove. */
    static final String ALLOC_JVM_ARGS = "-XX:-DoEscapeAnalysis";
    static final String BUDGET_FILE = "src/jmh/resources/jmh-budget.properties";

    /**
     * The hot paths under budget: the packet path as the plugin wires it ({@code all}), PredictionA's tick, reach and
     * hitbox ({@code Combat}: ReachA/B, HitboxA, Misplace; {@code HitValidator}), the backtrack and lag history
     * ({@code BacktrackWait}, {@code BacktrackStep}, {@code Lag}), WallA/WallC, KillAura, and one viewer's entity
     * history at the branch limit and settled ({@code TrackedPlayerBench}), and PredictionA's tick for 1.9+ clients,
     * ordinary and with every miss searched from the most skipped ticks ({@code ModernMovementBench}).
     */
    static final String[][] BUDGET = {
            {"ReplayBench", "family=none,all,Prediction,Combat,HitValidator,BacktrackWait,BacktrackStep,Lag,Wall,KillAura"},
            {"TrackedPlayerBench", "coarse=false"},
            {"ModernMovementBench", "protocol=340,767 client=legit,worst"},
    };

    private BenchMain() {
    }

    public static void main(String[] args) throws Exception {
        String budget = System.getProperty("budget", "");
        if (budget.isEmpty()) {
            Map<String, double[]> m = measure(new OptionsBuilder().parent(new CommandLineOptions(args)));
            write(report(m, null), "jmh-results.txt");
            return;
        }
        Map<String, double[]> measured = new LinkedHashMap<>();
        for (String[] b : BUDGET) {
            measured.putAll(measure(budgetOptions(b[0], b[1], args)));
        }
        Map<String, Double> alloc = new HashMap<>();
        for (String[] b : BUDGET) {
            for (Map.Entry<String, double[]> e : measure(allocOptions(b[0], b[1], args)).entrySet()) {
                alloc.put(e.getKey(), e.getValue()[1]);
            }
        }
        withAlloc(measured, alloc);
        Map<String, Double> work = work(measured);
        String java = javaMajor();
        String ownFile = System.getProperty("budget.file");
        Path file = Paths.get(ownFile == null ? BUDGET_FILE : ownFile);
        Properties stored = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                stored.load(in);
            }
        }
        if (budget.equals("update")) {
            for (Map.Entry<String, double[]> e : measured.entrySet()) {
                double[] v = e.getValue();
                if (ownFile != null) {
                    stored.setProperty(JmhBudget.key(java, e.getKey(), "nanos"), String.format(Locale.ROOT, "%.3f", v[0]));
                    stored.setProperty(JmhBudget.key(java, e.getKey(), "error"), String.format(Locale.ROOT, "%.3f", v[2]));
                }
                stored.setProperty(JmhBudget.key(java, e.getKey(), "alloc"), String.format(Locale.ROOT, "%.1f", v[1]));
            }
            for (Map.Entry<String, Double> e : work.entrySet()) {
                stored.setProperty(JmhBudget.key(java, e.getKey(), "work"), String.format(Locale.ROOT, "%.4f", e.getValue()));
            }
            storeSorted(stored, file);
            write(report(measured, null) + workReport(work, null), "jmh-budget.txt");
            System.out.println("Budget for Java " + java + " written to " + file.toAbsolutePath());
            return;
        }
        List<String> over = JmhBudget.over(measured, stored, java);
        String text = report(measured, stored);
        if (JmhBudget.anyTime(over)) {
            System.out.println("Over budget, measuring again: " + over);
            Map<String, double[]> again = new LinkedHashMap<>();
            for (String[] b : BUDGET) {
                again.putAll(measure(budgetOptions(b[0], b[1], args)));
            }
            withAlloc(again, alloc);
            over = JmhBudget.confirmed(over, JmhBudget.over(again, stored, java));
            text += "Measured again:\n" + report(again, stored);
        }
        for (Map.Entry<String, Double> e : work.entrySet()) {
            String w = stored.getProperty(JmhBudget.key(java, e.getKey(), "work"));
            if (w != null && e.getValue() > Double.parseDouble(w) * (1.0D + JmhBudget.TOLERANCE)) {
                over.add(e.getKey() + " work");
            }
        }
        write(text + workReport(work, stored), "jmh-budget.txt");
        if (!over.isEmpty()) {
            System.err.println("JMH budget exceeded (more than " + Math.round(JmhBudget.TOLERANCE * 100) + " %, "
                    + "ModernMovementBench time " + Math.round(JmhBudget.FORKED_TOLERANCE * 100) + " %): " + over);
            System.exit(1);
        }
    }

    /** One-tick simulations per packet of each {@code ModernMovementBench} row in {@code measured}. */
    private static Map<String, Double> work(Map<String, double[]> measured) {
        Map<String, Double> work = new LinkedHashMap<>();
        for (String id : measured.keySet()) {
            if (id.startsWith(JmhBudget.FORKED)) {
                String client = id.replaceAll(".* client=(\\S+).*", "$1");
                int protocol = Integer.parseInt(id.replaceAll(".* protocol=(\\d+).*", "$1"));
                work.put(id, ModernMovementBench.work(protocol, client));
            }
        }
        return work;
    }

    private static String workReport(Map<String, Double> work, Properties stored) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Double> e : work.entrySet()) {
            String w = stored == null ? null : stored.getProperty(JmhBudget.key(javaMajor(), e.getKey(), "work"));
            out.append(String.format(Locale.ROOT, "%-52s %12.4f simulations per packet, budget %s%n", e.getKey(),
                    e.getValue(), w == null ? "-" : w));
        }
        return out.toString();
    }

    private static ChainedOptionsBuilder budgetOptions(String bench, String params, String[] args) throws Exception {
        ChainedOptionsBuilder b = new OptionsBuilder().parent(new CommandLineOptions(args));
        b.include("\\." + bench + "\\.");
        for (String p : params.split(" ")) {
            String[] kv = p.split("=", 2);
            b.param(kv[0], kv[1].split(","));
        }
        return b;
    }

    /** One short fork per benchmark with {@link #ALLOC_JVM_ARGS}: its allocation does not vary between runs. */
    private static ChainedOptionsBuilder allocOptions(String bench, String params, String[] args) throws Exception {
        return budgetOptions(bench, params, args).forks(1).warmupIterations(1).warmupTime(TimeValue.seconds(1))
                .measurementIterations(1).measurementTime(TimeValue.seconds(2)).jvmArgsAppend(ALLOC_JVM_ARGS);
    }

    /** Puts the allocation forks' bytes into the time runs' rows. */
    private static void withAlloc(Map<String, double[]> measured, Map<String, Double> alloc) {
        for (Map.Entry<String, double[]> e : measured.entrySet()) {
            Double a = alloc.get(e.getKey());
            e.setValue(new double[] {e.getValue()[0], a == null ? Double.NaN : a, e.getValue()[2]});
        }
    }

    /** Runs {@code opts}; returns per benchmark id {time ns, bytes, the time's error in ns}, each per tick or op. */
    private static Map<String, double[]> measure(ChainedOptionsBuilder opts) throws Exception {
        Collection<RunResult> results = new Runner(opts.addProfiler(GCProfiler.class).build()).run();
        Map<String, Long> ticks = new HashMap<>();
        Map<String, double[]> out = new LinkedHashMap<>();
        for (RunResult r : results) {
            BenchmarkParams p = r.getParams();
            String bench = p.getBenchmark().substring(p.getBenchmark().lastIndexOf('.', p.getBenchmark().lastIndexOf('.') - 1) + 1);
            StringBuilder id = new StringBuilder(bench);
            for (String k : p.getParamsKeys()) {
                id.append(' ').append(k).append('=').append(p.getParam(k));
            }
            Result primary = r.getPrimaryResult();
            Result alloc = r.getSecondaryResults().get("·gc.alloc.rate.norm");
            if (alloc == null) {
                alloc = r.getSecondaryResults().get("gc.alloc.rate.norm");
            }
            double nanos = primary.getScore() * nanosPer(primary.getScoreUnit());
            double error = primary.getScoreError() * nanosPer(primary.getScoreUnit());
            double bytes = alloc == null ? Double.NaN : alloc.getScore();
            if (bench.startsWith("ReplayBench")) {
                long n = ticks.computeIfAbsent(p.getParam("set"), s -> {
                    try {
                        return ReplayBench.ticks(s);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
                nanos /= n;
                error /= n;
                bytes /= n;
            }
            out.put(id.toString(), new double[] {nanos, bytes, Double.isNaN(error) ? 0.0D : error});
        }
        return out;
    }

    private static String report(Map<String, double[]> m, Properties stored) {
        String java = javaMajor();
        StringBuilder out = new StringBuilder();
        out.append(String.format("JMH, JDK %s, %d cores%n", System.getProperty("java.version"),
                Runtime.getRuntime().availableProcessors()));
        out.append(String.format("%-52s %12s %10s %12s %10s %8s %10s %10s%n", "benchmark (ReplayBench: per client tick)",
                "ns", "+-", "budget ns", "+-", "change", "B", "B budget"));
        for (Map.Entry<String, double[]> e : m.entrySet()) {
            double[] v = e.getValue();
            String t = stored == null ? null : stored.getProperty(JmhBudget.key(java, e.getKey(), "nanos"));
            String te = stored == null ? null : stored.getProperty(JmhBudget.key(java, e.getKey(), "error"));
            String a = stored == null ? null : stored.getProperty(JmhBudget.key(java, e.getKey(), "alloc"));
            String change = t == null ? "-"
                    : String.format(Locale.ROOT, "%+.1f %%", 100.0D * (v[0] / Double.parseDouble(t) - 1.0D));
            out.append(String.format(Locale.ROOT, "%-52s %12.1f %10.1f %12s %10s %8s %10.1f %10s%n", e.getKey(), v[0],
                    v[2], t == null ? "-" : t, te == null ? "-" : te, change, v[1], a == null ? "-" : a));
        }
        return out.toString();
    }

    private static void write(String text, String name) throws IOException {
        System.out.print(text);
        Path dir = Paths.get("build");
        Files.createDirectories(dir);
        Files.write(dir.resolve(name), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void storeSorted(Properties p, Path file) throws IOException {
        StringBuilder out = new StringBuilder();
        out.append("# JMH budget (BenchMain): alloc in bytes per client tick (ReplayBench) or per op, measured with\n");
        out.append("# " + ALLOC_JVM_ARGS + ", work in simulations per packet; nanos and error (ns) only in a file for\n");
        out.append("# one machine (-Pbudget.file). Per Java major version. Update after a deliberate change:\n");
        out.append("# ./gradlew :replay:jmhBudget -Pbudget=update (and commit this file).\n");
        out.append("# CI checks against the base commit measured on its own runner; this file is the fallback. Take CI's\n");
        out.append("# JDK's values from a CI run's job summary: JDK builds differ.\n");
        for (Map.Entry<String, String> e : new TreeMap<>(asMap(p)).entrySet()) {
            out.append(e.getKey().replace(" ", "\\ ").replace("=", "\\=")).append('=').append(e.getValue()).append('\n');
        }
        Files.createDirectories(file.getParent());
        try (OutputStream o = Files.newOutputStream(file)) {
            o.write(out.toString().getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private static Map<String, String> asMap(Properties p) {
        Map<String, String> m = new HashMap<>();
        for (String k : p.stringPropertyNames()) {
            m.put(k, p.getProperty(k));
        }
        return m;
    }

    static String javaMajor() {
        String v = System.getProperty("java.version");
        return v.startsWith("1.") ? v.substring(2, 3) : v.split("[.+-]")[0];
    }

    private static double nanosPer(String unit) {
        if (unit.startsWith("ms")) {
            return 1e6;
        }
        if (unit.startsWith("us")) {
            return 1e3;
        }
        if (unit.startsWith("s/")) {
            return 1e9;
        }
        return 1.0;
    }
}
