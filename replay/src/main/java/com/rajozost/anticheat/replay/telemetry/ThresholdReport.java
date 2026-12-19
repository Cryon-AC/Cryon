package com.rajozost.anticheat.replay.telemetry;

import com.rajozost.anticheat.core.telemetry.TelemetryDay;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * F6: reads telemetry day files ({@code .tsv}, a file or a folder searched recursively, e.g. a clone of the upload
 * repository), merges them, fits the legit tail of every margin metric and every check's unflagged magnitudes
 * ({@link TailFit}) and writes the level legit sessions would pass at the chosen false-positive rate.
 * {@code ./gradlew :replay:thresholds -Dtelemetry=<dir|file> [-Dtelemetry.rate=1e-4] [-Dtelemetry.out=<file>]};
 * the rate is per player hour (1e-4 = one session per 10,000 player hours). See docs/TELEMETRY.md.
 */
public final class ThresholdReport {

    private ThresholdReport() {
    }

    public static void main(String[] args) throws IOException {
        String in = args.length > 0 ? args[0] : System.getProperty("telemetry", "");
        if (in.isEmpty()) {
            System.err.println("Usage: -Dtelemetry=<folder or .tsv> [-Dtelemetry.rate=1e-4] [-Dtelemetry.out=<file>]");
            System.exit(2);
            return;
        }
        double rate = Double.parseDouble(args.length > 1 ? args[1] : System.getProperty("telemetry.rate", "1e-4"));
        File root = new File(in);
        List<File> files = new ArrayList<>();
        collect(root, files);
        if (files.isEmpty()) {
            System.err.println("No .tsv telemetry files in " + root.getAbsolutePath());
            System.exit(1);
            return;
        }
        TelemetryDay all = merge(files);
        String report = report(all, files.size(), rate);
        String outPath = args.length > 2 ? args[2] : System.getProperty("telemetry.out", "");
        File out = outPath.isEmpty() ? new File(root.isDirectory() ? root : root.getParentFile(), "thresholds.md")
                : new File(outPath);
        Files.write(out.toPath(), report.getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        System.out.println("Written to " + out.getAbsolutePath());
    }

    static void collect(File f, List<File> out) {
        if (f.isFile()) {
            if (f.getName().endsWith(".tsv")) {
                out.add(f);
            }
            return;
        }
        File[] children = f.listFiles();
        if (children == null) {
            return;
        }
        java.util.Arrays.sort(children);
        for (File c : children) {
            if (!c.getName().startsWith(".")) {
                collect(c, out);
            }
        }
    }

    static TelemetryDay merge(List<File> files) throws IOException {
        // Tails as large as one day's: the union of each day's k largest is exactly the k largest of all days.
        TelemetryDay all = new TelemetryDay("all", TelemetryDay.CHECK_TAIL, TelemetryDay.METRIC_TAIL);
        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (text.startsWith(TelemetryDay.HEADER)) {
                all.merge(TelemetryDay.parse(text));
            }
        }
        return all;
    }

    /** The report as Markdown. */
    public static String report(TelemetryDay d, int days, double ratePerHour) {
        double hours = d.minutes / 60.0D;
        StringBuilder b = new StringBuilder(8192);
        b.append("# Thresholds from telemetry\n\n");
        b.append(String.format(Locale.ROOT, "%d day files, %d sessions, %.1f player hours. Target: legit passes a level"
                + " at most %s times per player hour (one session per %s player hours).%n%n", days, d.sessions, hours,
                num(ratePerHour), num(1.0D / ratePerHour)));
        b.append("## Margin metrics (each session's highest legit value)\n\n");
        b.append("| Metric | Check | Limit | Sessions | Max seen | Tail (k, xi, sigma) | Fitted end | Level at target |"
                + " Verdict |\n|---|---|---|---|---|---|---|---|---|\n");
        for (Map.Entry<String, TelemetryDay.MetricStats> e : d.metrics().entrySet()) {
            TelemetryDay.MetricStats m = e.getValue();
            TailFit fit = TailFit.fit(m.sessions.values(), m.sessions.offered());
            double level = fit == null ? Double.NaN : fit.levelForRate(ratePerHour, hours);
            b.append("| ").append(e.getKey()).append(" | ").append(m.check).append(" | ").append(num(m.limit))
                    .append(' ').append(m.unit).append(" | ").append(m.sessions.offered()).append(" | ")
                    .append(num(m.sessions.max())).append(" | ").append(tail(fit)).append(" | ")
                    .append(fit == null ? "-" : num(fit.endPoint())).append(" | ").append(num(level)).append(" | ")
                    .append(verdict(level, m.limit, fit)).append(" |\n");
        }
        b.append("\n## Checks\n\n");
        b.append("Failures and flags per check; the tail is each unflagged session's highest failure magnitude (what"
                + " the check measures beyond its limit), so its level is how far past the limit legit sessions go"
                + " at the target rate.\n\n");
        b.append("| Check | Failures | Flags | Flags / 1000 min | Sessions flagged | Unflagged with a failure | Max"
                + " unflagged | Tail (k, xi, sigma) | Level at target |\n|---|---|---|---|---|---|---|---|---|\n");
        for (Map.Entry<String, TelemetryDay.CheckStats> e : d.checks().entrySet()) {
            TelemetryDay.CheckStats c = e.getValue();
            TailFit fit = TailFit.fit(c.unflagged.values(), c.unflagged.offered());
            double level = fit == null ? Double.NaN : fit.levelForRate(ratePerHour, hours);
            double share = d.flaggedShare(e.getKey());
            b.append("| ").append(e.getKey()).append(" | ").append(c.failures).append(" | ").append(c.flags)
                    .append(" | ").append(num(d.flagsPerThousandMinutes(e.getKey()))).append(" | ")
                    .append(c.flaggedSessions).append(Double.isNaN(share) ? "" : String.format(Locale.ROOT,
                            " (%.2f%%)", 100.0D * share)).append(" | ").append(c.unflagged.offered()).append(" | ")
                    .append(num(c.unflagged.max())).append(" | ").append(tail(fit)).append(" | ").append(num(level))
                    .append(" |\n");
        }
        b.append("\nVerdicts: `tighten` = the level is below the limit (legit leaves room at the target rate); `keep`"
                + " = within 2 % of it; `at limit` = the level is above the limit. Sessions that failed the check"
                + " offer no value, so a metric's tail is cut at the limit: a fit can show room to tighten, never"
                + " that loosening is safe (see the check's failures and flags for that).\n");
        return b.toString();
    }

    private static String verdict(double level, double limit, TailFit fit) {
        if (fit == null) {
            return "too few sessions";
        }
        if (Double.isNaN(limit) || Double.isNaN(level)) {
            return "-";
        }
        if (level > limit) {
            return "at limit";
        }
        return level >= 0.98D * limit ? "keep" : "tighten";
    }

    private static String tail(TailFit fit) {
        return fit == null ? "-" : String.format(Locale.ROOT, "%d, %.3f, %s", fit.k, fit.xi, num(fit.sigma));
    }

    static String num(double v) {
        if (Double.isNaN(v)) {
            return "-";
        }
        if (Double.isInfinite(v)) {
            return v > 0 ? "inf" : "-inf";
        }
        if (v == Math.rint(v) && Math.abs(v) < 1e9) {
            return Long.toString((long) v);
        }
        return new java.math.BigDecimal(v).round(new java.math.MathContext(4)).stripTrailingZeros().toPlainString();
    }
}
