package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.grim.GrimReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Cryon against GrimAC ({@code docs/GRIM-BENCHMARK.md}): the same inputs through our checks and through
 * {@link GrimReference}, a port of the Grim checks that judge what the inputs hold, with Grim's default config and
 * alert thresholds.
 * <ul>
 *   <li><b>Traces</b>: every synthetic scenario ({@link SimScenarios}), the corpus and the archive (1.7/1.8 clients:
 *   Grim's 1.9+ branches are not ported). Per family: cheat traces caught (ours: a confirmed violation; Grim: a
 *   punishment group reaching its {@code [alert]} threshold), the time from the trace's start to that, and legit traces
 *   with an alert (and with any flag).</li>
 *   <li><b>Red team</b>: {@link RedTeam}'s search with Grim as the judge, for every attack whose families Grim's port
 *   covers; our hole comes from {@code RedTeamTest}'s private baseline, so only with {@code -Dredteam.dir}.</li>
 * </ul>
 * Families: only those where both sides have something to say. Where Grim has no check at all (autoclicker,
 * backtrack, fake lag, blink, shift) Grim's reach model and transaction timeout still run; where Grim has a check that
 * is not ported (prediction, knockback, aim) nothing is compared.
 * <p>
 * Fails when a family falls behind Grim that was level or ahead in {@code grim/baseline.tsv}, or when our own numbers
 * get worse than the baseline (fewer caught, more false alerts, a larger red-team hole). Opt-in, its own task and CI
 * job: {@code ./gradlew :replay:grimBenchmark [-Dredteam.dir=<folder>] [-Dgrim.update=true]}. The red-team rows are
 * compared with {@code grim.tsv} in that folder.
 */
@EnabledIfSystemProperty(named = "grimbench", matches = "true")
class GrimBenchmarkTest {

    private static final String BASELINE = "grim/baseline.tsv";
    private static final File BASELINE_SOURCE = new File("src/test/resources/" + BASELINE);
    /** The red-team rows of the baseline, in the private folder {@code -Dredteam.dir}. */
    private static final String HOLES = "grim.tsv";
    private static final File OUT = new File("build/grim-benchmark");
    /** A red-team hole may grow this much (relative) before it fails, as in {@code RedTeamTest}. */
    private static final double GROWTH = 0.05D;

    /** Benchmark families in report order, and the check families of ours that belong to each. */
    static final Map<String, String[]> FAMILIES = new LinkedHashMap<>();

    static {
        FAMILIES.put("Reach", new String[]{"Reach", "Misplace"});
        FAMILIES.put("Hitbox", new String[]{"Hitbox"});
        FAMILIES.put("Timer", new String[]{"Timer", "TickBase"});
        FAMILIES.put("Lag", new String[]{"Backtrack", "FakeLag", "Blink"});
        FAMILIES.put("PingSpoof", new String[]{"PingSpoof"});
        FAMILIES.put("AutoClicker", new String[]{"AutoClicker"});
    }

    /** Our check family's benchmark family, null when Grim's port has nothing comparable. */
    static String family(String checkFamily) {
        for (Map.Entry<String, String[]> e : FAMILIES.entrySet()) {
            if (Arrays.asList(e.getValue()).contains(checkFamily)) {
                return e.getKey();
            }
        }
        return null;
    }

    /** A Grim check's benchmark family. */
    static String grimFamily(String grimCheck) {
        switch (grimCheck) {
            case "Reach":
                return "Reach";
            case "Hitboxes":
                return "Hitbox";
            case "Timer":
            case "TimerLimit":
            case "NegativeTimer":
                return "Timer";
            case "TransactionOrder":
            case "BadPacketsO":
                return "PingSpoof";
            default:
                return "Lag"; // TransactionTimeout
        }
    }

    /** What Grim has for a benchmark family (report column). */
    static String grimHas(String family) {
        switch (family) {
            case "Reach":
                return "Reach";
            case "Hitbox":
                return "Hitboxes";
            case "Timer":
                return "Timer, TimerLimit (NegativeTimer eksperimentel)";
            case "PingSpoof":
                return "TransactionOrder, BadPacketsO";
            case "Lag":
                return "intet (kun reach-model + 60 s transaction-timeout)";
            default:
                return "intet";
        }
    }

    /** One trace through both. */
    static final class Run {
        final String name;
        final String label;
        final String expected;
        final boolean synthetic;
        /** The benchmark family a cheat trace is about (null: not comparable, or legit). */
        String family;
        long start;
        long end;
        final TreeSet<String> oursFlagged = new TreeSet<>();
        final TreeSet<String> oursConfirmed = new TreeSet<>();
        final TreeMap<String, Integer> oursCounts = new TreeMap<>();
        long oursFirstConfirmed = -1;
        /** First reported failure (confirmed or not) in a compared family: staff see every one in chat. */
        long oursFirstReport = -1;
        GrimReference grim;
        GrimReference grimExperimental;

        Run(String name, String label, String expected, boolean synthetic) {
            this.name = name;
            this.label = label;
            this.expected = expected;
            this.synthetic = synthetic;
        }

        boolean modelled() {
            return grim.modelled;
        }

        TreeSet<String> grimFamilies(boolean alertsOnly, GrimReference g) {
            TreeSet<String> out = new TreeSet<>();
            for (GrimReference.Flag f : g.flags) {
                if (!alertsOnly || f.alert) {
                    out.add(grimFamily(f.check));
                }
            }
            return out;
        }

        double seconds(long nanos) {
            return nanos < 0 ? Double.NaN : (nanos - start) / 1e9;
        }
    }

    /** Per family totals. */
    static final class Score {
        int cheat;
        int oursCaught;
        int grimCaught;
        int grimExpCaught;
        int oursFlagged;
        int grimFlagged;
        final List<Double> oursTimes = new ArrayList<>();
        final List<Double> oursFirstFlagTimes = new ArrayList<>();
        final List<Double> grimTimes = new ArrayList<>();
        int legit;
        int oursFalseAlerts;
        int grimFalseAlerts;
        int grimExpFalseAlerts;
        int oursFalseFlags;
        int grimFalseFlags;
        /** Red team: summed relative hole (ours / Grim's range end) of the family's attacks, and their count. */
        final List<String[]> holes = new ArrayList<>();
    }

    @Test
    void benchmark() throws IOException {
        long t0 = System.nanoTime();
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        List<Run> runs = new ArrayList<>();
        int skipped = 0;
        for (String[] f : manifest("/corpus/corpus.tsv")) {
            Run r = replay(f[0], f[1], f[2], null, false, cfg,
                    () -> CorpusTest.class.getResourceAsStream("/corpus/" + f[0]));
            skipped += keep(r, runs);
        }
        for (String[] f : manifest("/archive/archive.tsv")) {
            Run r = replay("archive/" + f[0], f[1], f.length > 4 ? f[4] : "-", null, false, cfg,
                    () -> CorpusTest.class.getResourceAsStream("/archive/" + f[0]));
            skipped += keep(r, runs);
        }
        int as17 = 0;
        for (SimScenarios.Scenario s : SimScenarios.all()) {
            if (s.protocol != Protocols.V1_8) {
                continue; // the port judges 1.8 clients
            }
            if (s.name.startsWith("sim17-")) {
                // The 1.8 generator behind a 1.7 version record: it aims as 1.8 does (MC-67665), which Grim judges by
                // its 1.7 rule (current look only). An artifact of the scenario, not of either anticheat.
                as17++;
                continue;
            }
            byte[] trace = s.trace();
            Run r = replay(s.name, s.label, s.expected, s.scope, true, cfg, () -> new ByteArrayInputStream(trace));
            skipped += keep(r, runs);
        }
        double traceSeconds = (System.nanoTime() - t0) / 1e9;

        Map<String, Score> scores = new LinkedHashMap<>();
        for (String fam : FAMILIES.keySet()) {
            scores.put(fam, new Score());
        }
        for (Run r : runs) {
            score(r, scores);
        }

        List<String[]> holes = RedTeamTest.baselineFile(HOLES) != null
                ? redTeam(cfg, scores) : Collections.emptyList();
        double seconds = (System.nanoTime() - t0) / 1e9;

        OUT.mkdirs();
        writeReport(runs, scores, holes, skipped, as17, traceSeconds, seconds);
        writeTsv(scores, new File(OUT, "baseline.tsv"));
        writeHoles(holes, new File(OUT, HOLES));
        if (Boolean.getBoolean("grim.update")) {
            BASELINE_SOURCE.getParentFile().mkdirs();
            writeTsv(scores, BASELINE_SOURCE);
            if (!holes.isEmpty()) {
                writeHoles(holes, RedTeamTest.baselineFile(HOLES));
            }
            System.out.println("grim benchmark: baseline rewritten -> " + BASELINE_SOURCE.getAbsolutePath());
            return;
        }
        List<String> problems = compare(scores, holes);
        System.out.println(String.format(Locale.ROOT, "grim benchmark: %d traces, %d attacks, %.0f s, %d problems, "
                + "report %s", runs.size(), holes.size(), seconds, problems.size(),
                new File(OUT, "report.md").getAbsolutePath()));
        if (!problems.isEmpty()) {
            fail("Grim benchmark:\n  " + String.join("\n  ", problems)
                    + "\nIntended? ./gradlew :replay:grimBenchmark -Dgrim.update=true");
        }
    }

    // ---- replay ---------------------------------------------------------------------------------------------------

    private static int keep(Run r, List<Run> runs) {
        if (!r.modelled() || r.label.equals("pending")) {
            return r.modelled() ? 0 : 1;
        }
        runs.add(r);
        return 0;
    }

    /** One trace through every replayable check (as {@link CorpusTest#run}) and through Grim's port. */
    static Run replay(String name, String label, String expected, String[] scope, boolean synthetic, CheckConfig cfg,
                      CorpusTest.IoSupplier source) throws IOException {
        Run r = new Run(name, label, expected, synthetic);
        r.grim = new GrimReference(false);
        r.grimExperimental = new GrimReference(true);
        ConnectionEvents tap = new ConnectionEventsTee(r.grim, r.grimExperimental);
        CorpusTest.run("", name, source, label, expected, () -> cfg, new CorpusTest.Probe() {
            @Override
            public void onViolation(Violation v) {
                if (scope != null && !SimScenarios.inScope(v.check, scope)) {
                    return;
                }
                String fam = family(v.check.family());
                if (fam == null || CorpusTest.cheatFamily(expected, v.check)
                        || CorpusTest.unknownFamily(expected, v.check)) {
                    return;
                }
                r.oursCounts.merge(v.check.id(), 1, Integer::sum);
                r.oursFlagged.add(fam);
                if (r.oursFirstReport < 0) {
                    r.oursFirstReport = r.grim.lastNanos;
                }
                if (v.confirmed) {
                    r.oursConfirmed.add(fam);
                    if (r.oursFirstConfirmed < 0) {
                        r.oursFirstConfirmed = r.grim.lastNanos;
                    }
                }
            }

            @Override
            public ConnectionEvents tap() {
                return tap;
            }

            @Override
            public void attach(PlayerContext ctx) {
            }

            @Override
            public void summary(String line) {
            }
        });
        r.start = r.grim.firstNanos;
        r.end = r.grim.lastNanos;
        r.family = label.equals("cheat") ? traceFamily(name, expected) : null;
        return r;
    }

    /** The benchmark family of a cheat trace: its first expected comparable check, else its name. */
    static String traceFamily(String name, String expected) {
        for (String id : expected.split(",")) {
            CheckType t = id.startsWith("!") || id.startsWith("~") ? null : CheckType.byId(id);
            String fam = t == null ? null : family(t.family());
            if (fam != null) {
                return fam;
            }
        }
        if (!expected.equals("-")) {
            return null; // a cheat our comparable families do not judge (KeepSprint, Velocity, ...)
        }
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("autoclicker") || n.contains("clicker")) {
            return "AutoClicker";
        }
        if (n.contains("backtrack") || n.contains("fakelag") || n.contains("blink") || n.contains("lagswitch")) {
            return "Lag";
        }
        if (n.contains("pingspoof") || n.contains("transaction")) {
            return "PingSpoof";
        }
        if (n.contains("timer") || n.contains("tickbase")) {
            return "Timer";
        }
        if (n.contains("hitbox")) {
            return "Hitbox";
        }
        if (n.contains("reach")) {
            return "Reach";
        }
        return null;
    }

    private static void score(Run r, Map<String, Score> scores) {
        if (r.label.equals("cheat")) {
            if (r.family == null) {
                return;
            }
            Score s = scores.get(r.family);
            s.cheat++;
            boolean ours = !r.oursConfirmed.isEmpty();
            boolean grim = r.grim.firstAlertNanos >= 0;
            s.oursCaught += ours ? 1 : 0;
            s.grimCaught += grim ? 1 : 0;
            s.grimExpCaught += r.grimExperimental.firstAlertNanos >= 0 ? 1 : 0;
            s.oursFlagged += r.oursFlagged.isEmpty() ? 0 : 1;
            s.grimFlagged += r.grim.flags.isEmpty() ? 0 : 1;
            if (ours) {
                s.oursTimes.add(r.seconds(r.oursFirstConfirmed));
                s.oursFirstFlagTimes.add(r.seconds(r.oursFirstReport));
            }
            if (grim) {
                s.grimTimes.add(r.seconds(r.grim.firstAlertNanos));
            }
            return;
        }
        // Legit: counted in every family, a false alert/flag in the family it fell in.
        TreeSet<String> grimAlerts = r.grimFamilies(true, r.grim);
        TreeSet<String> grimExpAlerts = r.grimFamilies(true, r.grimExperimental);
        TreeSet<String> grimFlags = r.grimFamilies(false, r.grim);
        for (Map.Entry<String, Score> e : scores.entrySet()) {
            String fam = e.getKey();
            Score s = e.getValue();
            s.legit++;
            s.oursFalseAlerts += r.oursConfirmed.contains(fam) ? 1 : 0;
            s.oursFalseFlags += r.oursFlagged.contains(fam) ? 1 : 0;
            s.grimFalseAlerts += grimAlerts.contains(fam) ? 1 : 0;
            s.grimExpFalseAlerts += grimExpAlerts.contains(fam) ? 1 : 0;
            s.grimFalseFlags += grimFlags.contains(fam) ? 1 : 0;
        }
    }

    // ---- red team -------------------------------------------------------------------------------------------------

    /**
     * Grim's hole for every comparable attack, next to ours from the private {@code holes.tsv}. Rows: attack, family,
     * unit, our advantage, Grim's advantage, Grim's setting, Grim's search range end, open (whole range passed).
     */
    private static List<String[]> redTeam(CheckConfig cfg, Map<String, Score> scores) throws IOException {
        Map<String, Double> ours = RedTeamTest.readBaseline();
        RedTeam team = new RedTeam(cfg, Integer.getInteger("redteam.budget", 150), (a, trace) -> {
            GrimReference g = new GrimReference(false);
            new TraceReader(new ByteArrayInputStream(trace)).replay(g);
            return g.counts;
        });
        String match = System.getProperty("grim.match", ".*");
        List<String[]> rows = new ArrayList<>();
        for (RedTeam.Attack a : RedTeam.all()) {
            String fam = attackFamily(a);
            if (fam == null || !a.id.matches(match) || !ours.containsKey(a.id)) {
                continue;
            }
            RedTeam.Hole h = team.search(a);
            double top = a.advantage.applyAsDouble(RedTeam.maxPoint(a));
            String grimAdv = h.best == null ? "FP" : fmt(h.advantage());
            String[] row = {a.id, fam, a.unit, fmt(ours.get(a.id)), grimAdv,
                    h.best == null ? "-" : a.describe(h.best.x), fmt(top), h.open() ? "open" : "-",
                    a.falsePositive ? "fp" : "cheat"};
            rows.add(row);
            scores.get(fam).holes.add(row);
            System.out.println("grim red team: " + a.id);
        }
        return rows;
    }

    /** The benchmark family of a red-team attack, null when Grim's port does not cover its scope. */
    static String attackFamily(RedTeam.Attack a) {
        if (a.floor || a.prediction || a.modern) {
            return null; // aim, velocity and movement: Grim's checks for them are not ported; its port is of 1.8 only
        }
        for (String s : a.scope) {
            if (s.equals("Prediction") || s.equals("Velocity") || s.equals("Aim")) {
                return null;
            }
        }
        String id = a.id;
        if (id.startsWith("clicker")) {
            return "AutoClicker";
        }
        if (id.startsWith("pingspoof")) {
            return "PingSpoof";
        }
        if (id.startsWith("timer") || id.startsWith("tickbase") || id.startsWith("serverlag")) {
            return "Timer";
        }
        if (id.startsWith("hitbox")) {
            return "Hitbox";
        }
        if (id.startsWith("reach") || id.startsWith("misplace")) {
            return "Reach";
        }
        if (id.contains("backtrack") || id.contains("fakelag") || id.startsWith("lagrange") || id.startsWith("blink")
                || id.startsWith("lagswitch") || id.contains("hold-")) {
            return "Lag";
        }
        return null;
    }

    // ---- baseline -------------------------------------------------------------------------------------------------

    private static void writeTsv(Map<String, Score> scores, File file) throws IOException {
        try (PrintWriter w = new PrintWriter(file, "UTF-8")) {
            w.println("# Grim benchmark baseline (GrimBenchmarkTest). ./gradlew :replay:grimBenchmark -Dgrim.update=true");
            w.println("# family\tcheat\tours caught\tgrim caught\tlegit\tours false alerts\tgrim false alerts");
            for (Map.Entry<String, Score> e : scores.entrySet()) {
                Score s = e.getValue();
                w.println(String.join("\t", "family", e.getKey(), "" + s.cheat, "" + s.oursCaught, "" + s.grimCaught,
                        "" + s.legit, "" + s.oursFalseAlerts, "" + s.grimFalseAlerts));
            }
            w.println("# attack\tfamily\tours\tgrim\topen\tkind");
        }
    }

    private static void writeHoles(List<String[]> holes, File file) throws IOException {
        try (PrintWriter w = new PrintWriter(file, "UTF-8")) {
            w.println("# Red-team rows of the Grim benchmark (GrimBenchmarkTest). Private: which attacks pass.");
            for (String[] h : holes) {
                w.println(String.join("\t", "attack", h[0], h[1], h[3], h[4], h[7], h[8]));
            }
        }
    }

    private static List<String> compare(Map<String, Score> scores, List<String[]> holes)
            throws IOException {
        List<String> problems = new ArrayList<>();
        InputStream in = GrimBenchmarkTest.class.getResourceAsStream("/" + BASELINE);
        assertNotNull(in, BASELINE + " missing: run with -Dgrim.update=true");
        Map<String, String[]> fam = new TreeMap<>();
        try (BufferedReader r = reader(in)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                fam.put(f[1], f);
            }
        }
        for (Map.Entry<String, Score> e : scores.entrySet()) {
            String name = e.getKey();
            Score s = e.getValue();
            String[] b = fam.get(name);
            if (b == null) {
                problems.add(name + ": not in the baseline");
                continue;
            }
            int bCheat = Integer.parseInt(b[2]);
            int bOurs = Integer.parseInt(b[3]);
            int bGrim = Integer.parseInt(b[4]);
            int bLegit = Integer.parseInt(b[5]);
            int bOursFp = Integer.parseInt(b[6]);
            int bGrimFp = Integer.parseInt(b[7]);
            if (bCheat == s.cheat && s.oursCaught < bOurs) {
                problems.add(name + ": we catch " + s.oursCaught + " of " + s.cheat + " cheat traces (baseline "
                        + bOurs + ")");
            }
            if (bLegit == s.legit && s.oursFalseAlerts > bOursFp) {
                problems.add(name + ": " + s.oursFalseAlerts + " legit traces with our alert (baseline " + bOursFp
                        + ")");
            }
            boolean wasLevel = bCheat == 0 || (double) bOurs / bCheat >= (double) bGrim / bCheat;
            if (wasLevel && s.cheat > 0 && s.oursCaught < s.grimCaught) {
                problems.add(name + ": behind Grim now, " + s.oursCaught + " vs " + s.grimCaught + " of " + s.cheat
                        + " caught");
            }
            if (bOursFp <= bGrimFp && s.oursFalseAlerts > s.grimFalseAlerts) {
                problems.add(name + ": more false alerts than Grim now, " + s.oursFalseAlerts + " vs "
                        + s.grimFalseAlerts);
            }
        }
        if (holes.isEmpty()) {
            return problems;
        }
        Map<String, String[]> att = new TreeMap<>();
        for (String line : Files.readAllLines(RedTeamTest.baselineFile(HOLES).toPath(), StandardCharsets.UTF_8)) {
            if (!line.isEmpty() && !line.startsWith("#")) {
                String[] f = line.split("\t", -1);
                att.put(f[1], f);
            }
        }
        for (String[] h : holes) {
            String[] b = att.get(h[0]);
            if (b == null) {
                problems.add(h[0] + ": red-team attack not in the baseline");
                continue;
            }
            double ours = parse(h[3]);
            double bOurs = parse(b[3]);
            double grim = parse(h[4]);
            double bGrim = parse(b[4]);
            boolean fp = h[8].equals("fp");
            // A false-positive attack (server lag): larger is better. A cheat: smaller is better.
            if (!fp && ours > bOurs * (1 + GROWTH) + 1e-9) {
                problems.add(h[0] + ": we are weaker than the baseline (settings in build/grim-benchmark/open.md)");
            }
            boolean wasLevel = fp ? bOurs >= bGrim : bOurs <= bGrim;
            boolean behind = fp ? ours < grim : ours > grim * (1 + GROWTH) + 1e-9;
            if (wasLevel && behind) {
                problems.add(h[0] + ": behind Grim now (settings in build/grim-benchmark/open.md)");
            }
        }
        return problems;
    }

    // ---- report ---------------------------------------------------------------------------------------------------

    private static void writeReport(List<Run> runs, Map<String, Score> scores, List<String[]> holes, int skipped,
                                    int as17, double traceSeconds, double seconds) throws IOException {
        StringBuilder md = new StringBuilder("## Cryon mod GrimAC\n\n");
        int legit = 0;
        int cheat = 0;
        for (Run r : runs) {
            legit += r.label.equals("legit") ? 1 : 0;
            cheat += r.label.equals("cheat") ? 1 : 0;
        }
        md.append(String.format(Locale.ROOT, "%d traces (corpus, arkiv, syntetiske): %d legit, %d cheat. Sprunget over: "
                + "%d 1.9+-traces (Grims 1.9+-grene er ikke porteret), %d `sim17-`-scenarier (1.8-generatoren bag en "
                + "1.7-versionspakke: sigter som 1.8, som Grim dømmer efter 1.7-reglen). Traces %.0f s, i alt %.0f s.%n%n",
                runs.size(), legit, cheat, skipped, as17, traceSeconds, seconds));
        md.append("Fanget: Cryon = bekræftet violation, Grim = punishment-gruppen når sin `[alert]`-grænse "
                + "(standard-`punishments.yml`). Tid: sekunder fra tracens start til det. Falske: legit-traces med "
                + "alert (med et hvilket som helst flag i parentes). Cryon første flag: median tid til den første "
                + "rapporterede fejl i familien på de fangede traces (staff ser hver fejl i chatten, som Grims alert; "
                + "Grim alerter på sin første Reach-violation).\n\n");
        md.append("| Familie | Grim har | Cheat-traces | Cryon fanget | Grim fanget | Cryon median tid | Cryon første flag "
                + "| Grim median tid | Legit | Cryon falske | Grim falske | Vinder |\n"
                + "|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Map.Entry<String, Score> e : scores.entrySet()) {
            Score s = e.getValue();
            md.append("| ").append(e.getKey()).append(" | ").append(grimHas(e.getKey())).append(" | ").append(s.cheat)
                    .append(" | ").append(pct(s.oursCaught, s.cheat)).append(s.cheat == 0 ? "" : " · flag " + s.oursFlagged)
                    .append(" | ").append(pct(s.grimCaught, s.cheat)).append(s.cheat == 0 ? "" : " · flag " + s.grimFlagged)
                    .append(s.grimExpCaught != s.grimCaught ? " · eksp. " + s.grimExpCaught : "")
                    .append(" | ").append(median(s.oursTimes)).append(" | ").append(median(s.oursFirstFlagTimes))
                    .append(" | ").append(median(s.grimTimes))
                    .append(" | ").append(s.legit)
                    .append(" | ").append(s.oursFalseAlerts).append(" (").append(s.oursFalseFlags).append(")")
                    .append(" | ").append(s.grimFalseAlerts).append(" (").append(s.grimFalseFlags).append(")")
                    .append(s.grimExpFalseAlerts != s.grimFalseAlerts ? " eksp. " + s.grimExpFalseAlerts : "")
                    .append(" | ").append(winner(s)).append(" |\n");
        }
        StringBuilder open = new StringBuilder();
        if (!holes.isEmpty()) {
            open.append("\n### Red team: største fordel uden et eneste flag\n\n");
            open.append("Samme søgning (`RedTeam`) med Grim som dommer; Cryons hul fra `holes.tsv`. Server-lag-"
                    + "angreb (fp) er legit spillere: der er større bedre (mere lag før falsk flag).\n\n");
            open.append("| Angreb | Familie | Enhed | Cryon | Grim | Grims indstilling | Vinder |\n"
                    + "|---|---|---|---|---|---|---|\n");
            for (String[] h : holes) {
                String grim = h[7].equals("open") ? "≥ " + h[6] + " (hele området)" : h[4];
                open.append("| ").append(h[0]).append(h[8].equals("fp") ? " (fp)" : "").append(" | ").append(h[1])
                        .append(" | ").append(h[2]).append(" | ").append(h[3]).append(" | ").append(grim)
                        .append(" | ").append(h[5]).append(" | ").append(holeWinner(h)).append(" |\n");
            }
        }
        open.append("\n### Kun Grim alerter\n\nTraces (også uden for familierne, fx KeepSprint- eller Wall-cheats) hvor "
                + "Grim alerter og Cryon ikke har en bekræftet violation i en sammenlignelig familie. Spor til review: "
                + "en Grim-falsk på et cheat-trace eller noget, vi overser.\n\n");
        int onlyGrim = 0;
        for (Run r : runs) {
            if (r.grim.firstAlertNanos >= 0 && r.oursConfirmed.isEmpty()) {
                onlyGrim++;
                open.append("- `").append(r.name).append("` (").append(r.label).append("): Grim ")
                        .append(r.grim.counts).append(r.oursCounts.isEmpty() ? "" : ", Cryon-flag " + r.oursCounts)
                        .append('\n');
            }
        }
        open.append(onlyGrim == 0 ? "Ingen.\n" : "");
        md.append("\n<details><summary>Pr. trace</summary>\n\n| Trace | Label | Familie | Cryon | Grim | Grim-flag |\n"
                + "|---|---|---|---|---|---|\n");
        for (Run r : runs) {
            md.append("| ").append(r.name).append(r.synthetic ? " *" : "").append(" | ").append(r.label).append(" | ")
                    .append(r.family == null ? "-" : r.family).append(" | ")
                    .append(r.oursConfirmed.isEmpty() ? (r.oursFlagged.isEmpty() ? "-" : "flag " + r.oursFlagged)
                            : "alert " + r.oursConfirmed + String.format(Locale.ROOT, " %.1f s (flag %.1f s)",
                            r.seconds(r.oursFirstConfirmed), r.seconds(r.oursFirstReport)))
                    .append(" | ")
                    .append(r.grim.firstAlertNanos >= 0 ? "alert " + r.grim.alertingChecks().keySet()
                            + String.format(Locale.ROOT, " %.1f s", r.seconds(r.grim.firstAlertNanos))
                            : r.grim.flags.isEmpty() ? "-" : "flag")
                    .append(" | ").append(r.grim.counts.isEmpty() ? "-" : r.grim.counts.toString()).append(" |\n");
        }
        md.append("\n</details>\n");
        // Local only: CI shows and uploads report.md.
        Files.write(new File(OUT, "open.md").toPath(), open.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(OUT, "report.md").toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Who leads on catching and on false alerts; both named when they split. */
    private static String winner(Score s) {
        int caught = s.cheat == 0 ? 0 : Integer.compare(s.oursCaught, s.grimCaught);
        int clean = Integer.compare(s.grimFalseAlerts, s.oursFalseAlerts);
        if (caught >= 0 && clean >= 0) {
            return caught + clean == 0 ? "lige" : "Cryon";
        }
        if (caught <= 0 && clean <= 0) {
            return "Grim";
        }
        return caught > 0 ? "Cryon fanger flere, Grim færre falske" : "Grim fanger flere, Cryon færre falske";
    }

    private static String holeWinner(String[] h) {
        if (h[4].equals("FP")) {
            return "Cryon (Grim flagger vanilla)";
        }
        double ours = parse(h[3]);
        double grim = h[7].equals("open") ? Double.POSITIVE_INFINITY : parse(h[4]);
        if (h[7].equals("open") && ours >= parse(h[6]) - 1e-9) {
            return "lige (begge hele området)";
        }
        if (h[8].equals("fp")) {
            return ours > grim + 1e-9 ? "Cryon" : ours < grim - 1e-9 ? "Grim" : "lige";
        }
        return ours < grim - 1e-9 ? "Cryon" : ours > grim + 1e-9 ? "Grim" : "lige";
    }

    private static double parse(String v) {
        return v.equals("FP") ? 0.0D : Double.parseDouble(v);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static String pct(int n, int of) {
        return of == 0 ? "-" : String.format(Locale.ROOT, "%d (%.0f %%)", n, 100.0D * n / of);
    }

    private static String median(List<Double> v) {
        if (v.isEmpty()) {
            return "-";
        }
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        return String.format(Locale.ROOT, "%.1f s", s.get(s.size() / 2));
    }

    private static List<String[]> manifest(String path) throws IOException {
        List<String[]> out = new ArrayList<>();
        try (BufferedReader r = reader(CorpusTest.class.getResourceAsStream(path))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    out.add(line.split("\t"));
                }
            }
        }
        return out;
    }

    private static BufferedReader reader(InputStream in) {
        assertNotNull(in);
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    }
}
