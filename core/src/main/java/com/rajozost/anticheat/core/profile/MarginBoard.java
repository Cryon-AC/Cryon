package com.rajozost.anticheat.core.profile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code /ac margins}: for each measured value, the closest any player came to the check's limit without failing
 * that check, over the whole server and across restarts. Shows how much room the legit players leave (a value near
 * its limit warns of a false positive before it happens; a value far below says the limit could be stricter).
 * Thread-safe; a few dozen entries, no allocation per offer.
 */
public final class MarginBoard {

    /** One measured value. */
    public static final class Entry {
        public final String metric;
        public final String unit;
        /** The limit the check fails beyond, or NaN when it has none to show. */
        public final double limit;
        public final String check;
        public double value = Double.NaN;
        public String player = "";
        public long millis;
        public long players;

        Entry(String metric, String check, String unit, double limit) {
            this.metric = metric;
            this.check = check;
            this.unit = unit;
            this.limit = limit;
        }

        /** Share of the limit reached, or NaN. */
        public double share() {
            return Double.isNaN(limit) || limit == 0.0D || Double.isNaN(value) ? Double.NaN : value / limit;
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /** Declares a value (once, at start); later declarations keep the recorded maximum. */
    public synchronized void define(String metric, String check, String unit, double limit) {
        Entry old = entries.get(metric);
        Entry e = new Entry(metric, check, unit, limit);
        if (old != null) {
            e.value = old.value;
            e.player = old.player;
            e.millis = old.millis;
            e.players = old.players;
        }
        entries.put(metric, e);
    }

    /** A player's highest value so far, from a session that has not failed the check. */
    public synchronized void offer(String metric, double value, String player, long millis) {
        Entry e = entries.get(metric);
        if (e == null || Double.isNaN(value) || Double.isInfinite(value) || value <= 0.0D) {
            return;
        }
        if (Double.isNaN(e.value) || value > e.value) {
            e.value = value;
            e.player = player;
            e.millis = millis;
        }
    }

    /** Counts a session that contributed to a value (once per session, when it ends). */
    public synchronized void counted(String metric) {
        Entry e = entries.get(metric);
        if (e != null) {
            e.players++;
        }
    }

    public synchronized void reset() {
        for (Entry e : entries.values()) {
            e.value = Double.NaN;
            e.player = "";
            e.millis = 0L;
            e.players = 0L;
        }
    }

    /** Copies of the entries, in declaration order. */
    public synchronized List<Entry> entries() {
        List<Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries.values()) {
            Entry c = new Entry(e.metric, e.check, e.unit, e.limit);
            c.value = e.value;
            c.player = e.player;
            c.millis = e.millis;
            c.players = e.players;
            out.add(c);
        }
        return out;
    }

    /** One line per recorded value: {@code metric=value;millis;players;player}. */
    public synchronized String save() {
        StringBuilder sb = new StringBuilder("# AntiCheat189 /ac margins (metric=value;millis;sessions;player)\n");
        for (Entry e : entries.values()) {
            if (!Double.isNaN(e.value)) {
                sb.append(e.metric).append('=').append(e.value).append(';').append(e.millis).append(';')
                        .append(e.players).append(';').append(e.player).append('\n');
            }
        }
        return sb.toString();
    }

    /** Reads {@link #save()}'s text into the declared values; unknown or broken lines are skipped. */
    public synchronized void load(String text) {
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (line.startsWith("#") || eq <= 0) {
                continue;
            }
            Entry e = entries.get(line.substring(0, eq));
            String[] f = line.substring(eq + 1).split(";", 4);
            if (e == null || f.length < 4) {
                continue;
            }
            try {
                e.value = Double.parseDouble(f[0]);
                e.millis = Long.parseLong(f[1]);
                e.players = Long.parseLong(f[2]);
                e.player = f[3].trim();
            } catch (NumberFormatException ex) {
                e.value = Double.NaN;
            }
        }
    }
}
