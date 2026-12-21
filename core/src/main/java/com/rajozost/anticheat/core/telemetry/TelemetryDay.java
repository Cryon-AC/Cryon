package com.rajozost.anticheat.core.telemetry;

import java.util.Map;
import java.util.TreeMap;

/**
 * One server's telemetry for one day: player sessions and minutes, and per check the failures, the flags (confirmed
 * failures), how many sessions failed or were flagged, and the upper tail of the highest failure magnitude in each
 * session that was never flagged by that check. Per margin metric ({@code /ac margins}) the upper tail of each
 * session's highest legit value. Written as a small text file ({@link #write}, {@link #parse}); several days merge
 * into one ({@link #merge}) for the threshold fit. Not thread-safe.
 */
public final class TelemetryDay {

    public static final String HEADER = "# Cryon telemetry 1";
    /** The same format, written before the plugin was named Cryon. */
    public static final String OLD_HEADER = "# AntiCheat189 telemetry 1";

    /** Whether {@code text} is a telemetry day (either header). */
    public static boolean isDay(String text) {
        return text.startsWith(HEADER) || text.startsWith(OLD_HEADER);
    }
    /** Tail kept per check and per metric in one day's file. */
    public static final int CHECK_TAIL = 128;
    public static final int METRIC_TAIL = 256;

    /** One check's counts. */
    public static final class CheckStats {
        public long failures;
        public long flags;
        public long failedSessions;
        public long flaggedSessions;
        /** Per session that failed but was never flagged by this check: its highest failure magnitude. */
        public final TailSample unflagged;

        CheckStats(int tail) {
            this.unflagged = new TailSample(tail);
        }
    }

    /** One margin metric: each session's highest legit value (sessions that failed its check offer none). */
    public static final class MetricStats {
        public final String check;
        public final String unit;
        /** The limit the check fails beyond when the day was written, or NaN. */
        public double limit;
        public final TailSample sessions;

        MetricStats(String check, String unit, double limit, int tail) {
            this.check = check;
            this.unit = unit;
            this.limit = limit;
            this.sessions = new TailSample(tail);
        }
    }

    public final String day;
    public String server = "";
    public String build = "";
    public long sessions;
    public double minutes;
    private final int checkTail;
    private final int metricTail;
    private final Map<String, CheckStats> checks = new TreeMap<>();
    private final Map<String, MetricStats> metrics = new TreeMap<>();

    public TelemetryDay(String day) {
        this(day, CHECK_TAIL, METRIC_TAIL);
    }

    /** With other tail sizes (a merge of many days keeps more). */
    public TelemetryDay(String day, int checkTail, int metricTail) {
        this.day = day;
        this.checkTail = checkTail;
        this.metricTail = metricTail;
    }

    public CheckStats check(String id) {
        return checks.computeIfAbsent(id, k -> new CheckStats(checkTail));
    }

    public MetricStats metric(String name, String check, String unit, double limit) {
        MetricStats m = metrics.get(name);
        if (m == null) {
            m = new MetricStats(check, unit, limit, metricTail);
            metrics.put(name, m);
        } else if (!Double.isNaN(limit)) {
            m.limit = limit;
        }
        return m;
    }

    public Map<String, CheckStats> checks() {
        return checks;
    }

    public Map<String, MetricStats> metrics() {
        return metrics;
    }

    /** Flags per 1,000 player minutes, NaN without minutes. */
    public double flagsPerThousandMinutes(String id) {
        CheckStats c = checks.get(id);
        return minutes <= 0.0D ? Double.NaN : 1000.0D * (c == null ? 0L : c.flags) / minutes;
    }

    /** Share of sessions flagged by the check, NaN without sessions. */
    public double flaggedShare(String id) {
        CheckStats c = checks.get(id);
        return sessions <= 0L ? Double.NaN : (double) (c == null ? 0L : c.flaggedSessions) / sessions;
    }

    /** Adds another day (or server) to this one. */
    public void merge(TelemetryDay o) {
        sessions += o.sessions;
        minutes += o.minutes;
        for (Map.Entry<String, CheckStats> e : o.checks.entrySet()) {
            CheckStats to = check(e.getKey());
            CheckStats from = e.getValue();
            to.failures += from.failures;
            to.flags += from.flags;
            to.failedSessions += from.failedSessions;
            to.flaggedSessions += from.flaggedSessions;
            to.unflagged.merge(from.unflagged);
        }
        for (Map.Entry<String, MetricStats> e : o.metrics.entrySet()) {
            MetricStats from = e.getValue();
            metric(e.getKey(), from.check, from.unit, from.limit).sessions.merge(from.sessions);
        }
    }

    // ---- text format -----------------------------------------------------------------------------------------------

    public String write() {
        StringBuilder b = new StringBuilder(4096);
        b.append(HEADER).append('\n');
        b.append("# check\t<id>\t<failures>\t<flags>\t<failed sessions>\t<flagged sessions>\t<unflagged sessions with"
                + " a failure>\t<their highest magnitudes, largest kept>\n");
        b.append("# metric\t<name>\t<check>\t<unit>\t<limit>\t<sessions measured>\t<their highest values, largest"
                + " kept>\n");
        b.append("day\t").append(day).append('\n');
        b.append("server\t").append(clean(server)).append('\n');
        b.append("build\t").append(clean(build)).append('\n');
        b.append("sessions\t").append(sessions).append('\n');
        b.append("minutes\t").append(number(minutes)).append('\n');
        for (Map.Entry<String, CheckStats> e : checks.entrySet()) {
            CheckStats c = e.getValue();
            b.append("check\t").append(e.getKey()).append('\t').append(c.failures).append('\t').append(c.flags)
                    .append('\t').append(c.failedSessions).append('\t').append(c.flaggedSessions).append('\t')
                    .append(c.unflagged.offered()).append('\t');
            values(b, c.unflagged);
            b.append('\n');
        }
        for (Map.Entry<String, MetricStats> e : metrics.entrySet()) {
            MetricStats m = e.getValue();
            b.append("metric\t").append(e.getKey()).append('\t').append(m.check).append('\t').append(clean(m.unit))
                    .append('\t').append(number(m.limit)).append('\t').append(m.sessions.offered()).append('\t');
            values(b, m.sessions);
            b.append('\n');
        }
        return b.toString();
    }

    /** Reads {@link #write}'s text; unknown lines are skipped (a newer plugin may add some). */
    public static TelemetryDay parse(String text) {
        return parse(text, CHECK_TAIL, METRIC_TAIL);
    }

    public static TelemetryDay parse(String text, int checkTail, int metricTail) {
        String[] lines = text.split("\n");
        String day = "";
        for (String line : lines) {
            if (line.startsWith("day\t")) {
                day = line.substring(4).trim();
                break;
            }
        }
        TelemetryDay d = new TelemetryDay(day, checkTail, metricTail);
        for (String raw : lines) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            try {
                switch (f[0]) {
                    case "server":
                        d.server = f[1];
                        break;
                    case "build":
                        d.build = f[1];
                        break;
                    case "sessions":
                        d.sessions = Long.parseLong(f[1]);
                        break;
                    case "minutes":
                        d.minutes = Double.parseDouble(f[1]);
                        break;
                    case "check": {
                        if (f.length < 8) {
                            break;
                        }
                        CheckStats c = d.check(f[1]);
                        c.failures += Long.parseLong(f[2]);
                        c.flags += Long.parseLong(f[3]);
                        c.failedSessions += Long.parseLong(f[4]);
                        c.flaggedSessions += Long.parseLong(f[5]);
                        c.unflagged.restore(Long.parseLong(f[6]), parseValues(f[7]));
                        break;
                    }
                    case "metric": {
                        if (f.length < 7) {
                            break;
                        }
                        d.metric(f[1], f[2], f[3], Double.parseDouble(f[4])).sessions
                                .restore(Long.parseLong(f[5]), parseValues(f[6]));
                        break;
                    }
                    default:
                        break;
                }
            } catch (RuntimeException ignored) {
                // A damaged line: the rest of the day still counts.
            }
        }
        return d;
    }

    private static void values(StringBuilder b, TailSample s) {
        double[] v = s.values();
        for (int i = v.length - 1; i >= 0; i--) {
            if (i != v.length - 1) {
                b.append(',');
            }
            b.append(number(v[i]));
        }
    }

    private static double[] parseValues(String s) {
        if (s.trim().isEmpty()) {
            return new double[0];
        }
        String[] p = s.split(",");
        double[] v = new double[p.length];
        for (int i = 0; i < p.length; i++) {
            v[i] = Double.parseDouble(p[i].trim());
        }
        return v;
    }

    static String number(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return Double.toString(v);
        }
        if (v == 0.0D) {
            return "0";
        }
        return new java.math.BigDecimal(v).round(new java.math.MathContext(6)).stripTrailingZeros().toPlainString();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
