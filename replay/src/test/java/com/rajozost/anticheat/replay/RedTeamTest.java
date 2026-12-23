package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The automatic red team ({@link RedTeam}, docs/REDTEAM.md): searches every cheat's settings for the strongest one no
 * check flags and writes the hole map, {@code build/redteam/hulkort.md} and {@code build/redteam/holes.tsv}. The settings
 * stay in those local files. A vanilla setting that is flagged fails the run. So does a hole that grew (a check got
 * weaker) against {@code holes.tsv} in {@code -Dredteam.dir}: that baseline is private, and without the property nothing
 * is compared. Opt-in, its own task:
 * {@code ./gradlew :replay:redTeam [-Dredteam.dir=<folder>] [-Dredteam.match=<regex on the id>] [-Dredteam.update=true]}.
 */
@EnabledIfSystemProperty(named = "redteam", matches = "true")
class RedTeamTest {

    private static final File OUT = new File("build/redteam");
    /** A hole may grow this much (relative) before it fails: the search path moves when a check changes. */
    private static final double GROWTH = 0.05D;

    @Test
    void redTeam() throws IOException {
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        int budget = Integer.getInteger("redteam.budget", 150);
        String match = System.getProperty("redteam.match", ".*");
        long start = System.nanoTime();
        List<RedTeam.Hole> holes = searchAll(cfg, budget, match);
        double seconds = (System.nanoTime() - start) / 1e9;
        OUT.mkdirs();
        Files.write(new File(OUT, "holes.tsv").toPath(), tsv(holes).getBytes(StandardCharsets.UTF_8));
        if (Boolean.getBoolean("redteam.update")) {
            if (!match.equals(".*")) {
                fail("-Dredteam.update=true needs every attack (no -Dredteam.match)");
            }
            File file = baselineFile("holes.tsv");
            if (file == null) {
                fail("-Dredteam.update=true needs -Dredteam.dir=<folder of the private baseline>");
            }
            Files.write(file.toPath(), baselineTsv(holes).getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Double> baseline = readBaseline();
        List<String> problems = new ArrayList<>();
        for (RedTeam.Hole h : holes) {
            if (!h.vanilla.passed()) {
                problems.add(h.attack.id + ": vanilla-indstillingen flagger " + RedTeam.flags(h.vanilla.flags)
                        + " (falsk positiv i generatorens scope)");
            }
            Double was = baseline.get(h.attack.id);
            if (was != null && h.attack.falsePositive && h.advantage() < was * (1 - GROWTH) - 1e-6) {
                problems.add(String.format(Locale.ROOT, "%s: legit tåler %s mindre (nyt falsk flag)",
                        h.attack.id, change(was, h)));
            } else if (was != null && !h.attack.falsePositive && h.advantage() > was * (1 + GROWTH) + 1e-6) {
                problems.add(String.format(Locale.ROOT, "%s: hullet voksede %s (et check blev svagere)",
                        h.attack.id, change(was, h)));
            }
        }
        Files.write(new File(OUT, "hulkort.md").toPath(), report(holes, baseline, problems, seconds)
                .getBytes(StandardCharsets.UTF_8));
        System.out.println(String.format(Locale.ROOT, "redteam: %d angreb på %.0f s, %d problemer, %s", holes.size(),
                seconds, problems.size(), new File(OUT, "hulkort.md").getAbsolutePath()));
        if (!problems.isEmpty() && !Boolean.getBoolean("redteam.update")) {
            fail("red team:\n  " + String.join("\n  ", problems)
                    + "\nBevidst? ./gradlew :replay:redTeam -Dredteam.update=true");
        }
    }

    /**
     * Searches the attacks side by side ({@code -Dredteam.threads}, default one per core), each with its own
     * {@link RedTeam}: a search depends only on its attack (its seeds and random come from the id), so the holes are the
     * same for any number of threads. Returned in {@link RedTeam#all}'s order.
     */
    private static List<RedTeam.Hole> searchAll(CheckConfig cfg, int budget, String match) throws IOException {
        int threads = Integer.getInteger("redteam.threads", Runtime.getRuntime().availableProcessors());
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<RedTeam.Hole>> searches = new ArrayList<>();
            for (RedTeam.Attack a : RedTeam.all()) {
                if (!a.id.matches(match)) {
                    continue;
                }
                searches.add(pool.submit(() -> {
                    RedTeam.Hole h = new RedTeam(cfg, budget).search(a);
                    System.out.println(String.format(Locale.ROOT, "redteam %-28s %s  (%d evalueringer, %.1f s)", a.id,
                            h.vanilla.passed() ? "ok" : "VANILLA FLAGGER " + RedTeam.flags(h.vanilla.flags),
                            h.evaluations, h.seconds));
                    return h;
                }));
            }
            List<RedTeam.Hole> holes = new ArrayList<>();
            for (Future<RedTeam.Hole> f : searches) {
                holes.add(f.get());
            }
            return holes;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (ExecutionException e) {
            throw new IOException("red team search failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    static String num(double v) {
        return RedTeam.trim(String.format(Locale.ROOT, Math.abs(v) >= 10 ? "%.1f" : "%.3f", v));
    }

    /** How far a hole is from the baseline, without its size. */
    private static String change(double was, RedTeam.Hole h) {
        return was == 0 ? "fra 0" : String.format(Locale.ROOT, "%.0f %%", 100 * Math.abs(h.advantage() / was - 1));
    }

    /** A file of the private baseline ({@code -Dredteam.dir}, an absolute path), null when no folder is given. */
    static File baselineFile(String name) {
        String dir = System.getProperty("redteam.dir", "");
        return dir.isEmpty() ? null : new File(dir, name);
    }

    /** The baseline: only what the comparison needs. */
    private static String baselineTsv(List<RedTeam.Hole> holes) {
        StringBuilder b = new StringBuilder("# Red team baseline (RedTeamTest), written with "
                + "./gradlew :replay:redTeam -Dredteam.update=true\n# attack\tlimit\n");
        for (RedTeam.Hole h : holes) {
            b.append(h.attack.id).append('\t').append(String.format(Locale.ROOT, "%.6f", h.advantage())).append('\n');
        }
        return b.toString();
    }

    private static String tsv(List<RedTeam.Hole> holes) {
        StringBuilder b = new StringBuilder();
        b.append("# Red team hole map: the largest advantage no check flagged per attack (RedTeamTest).\n");
        b.append("# Written with ./gradlew :replay:redTeam -Dredteam.update=true\n");
        b.append("# attack\tadvantage\tunit\tsetting\tconfirmed\tcaught above by\n");
        for (RedTeam.Hole h : holes) {
            b.append(h.attack.id).append('\t').append(String.format(Locale.ROOT, "%.6f", h.advantage())).append('\t').append(h.attack.unit)
                    .append('\t').append(h.best == null ? "-" : h.attack.describe(h.best.x)).append('\t')
                    .append(h.confirmPassed).append('/').append(h.confirmSeeds).append('\t')
                    .append(h.caughtAbove == null ? "-" : num(h.caughtAbove.advantage) + ": "
                            + RedTeam.flags(h.caughtAbove.flags))
                    .append('\n');
        }
        return b.toString();
    }

    private static String report(List<RedTeam.Hole> holes, Map<String, Double> baseline, List<String> problems,
                                 double seconds) {
        StringBuilder md = new StringBuilder("## Red team: hulkort\n\n");
        md.append(String.format(Locale.ROOT, "%d angreb, %.0f s. Hvert hul er den stærkeste indstilling, ingen check "
                + "flagger på %d seeds (jump reset: 10); \"nye seeds\" er en kontrol på 5 andre. ", holes.size(), seconds, RedTeam.SEED_COUNT));
        md.append(problems.isEmpty() ? "**Ingen huller voksede.**\n\n" : "**" + problems.size() + " problemer:**\n\n");
        for (String p : problems) {
            md.append("- ").append(p).append('\n');
        }
        md.append("\n| Angreb | Snyd | Max fordel uden flag | Indstilling | Nye seeds rene | Faktisk hold | "
                + "Næste trin fanges af | Mod baseline |\n|---|---|---|---|---|---|---|---|\n");
        for (RedTeam.Hole h : holes) {
            Double was = baseline.get(h.attack.id);
            String change = was == null ? "ny" : Math.abs(was - h.advantage()) < 1e-6 ? "" : num(was) + " → "
                    + num(h.advantage());
            md.append("| `").append(h.attack.id).append("` | ").append(h.attack.cheat).append(" | ");
            if (!h.vanilla.passed()) {
                md.append("vanilla flagger: ").append(RedTeam.flags(h.vanilla.flags)).append(" | | | | | ")
                        .append(change).append(" |\n");
                continue;
            }
            md.append(h.open() ? "**≥ " : h.advantage() > 0 ? "**" : "").append(num(h.advantage())).append(' ')
                    .append(h.attack.unit).append(h.advantage() > 0 ? "**" : "").append(" | ")
                    .append(h.attack.describe(h.best.x)).append(" | ").append(h.confirmPassed).append('/')
                    .append(h.confirmSeeds).append(" | ").append(h.best.effect()).append(" | ")
                    .append(h.caughtAbove == null ? "-" : num(h.caughtAbove.advantage) + ": "
                            + RedTeam.flags(h.caughtAbove.flags))
                    .append(" | ").append(change).append(" |\n");
        }
        return md.toString();
    }

    /** Attack to hole; empty without {@code -Dredteam.dir}. A folder without the file fails: nothing would be compared. */
    static Map<String, Double> readBaseline() throws IOException {
        Map<String, Double> out = new TreeMap<>();
        File file = baselineFile("holes.tsv");
        if (file == null) {
            return out;
        }
        try (BufferedReader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                out.put(f[0], Double.parseDouble(f[1]));
            }
        }
        return out;
    }
}
