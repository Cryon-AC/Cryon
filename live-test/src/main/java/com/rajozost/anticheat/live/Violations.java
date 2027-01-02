package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.check.Check;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The check lines of the plugin's {@code violations.log}, per player and check. */
public final class Violations {

    /** {@code <date> <time> <player> <uuid> <Check>(<rule>) count=<n> ... [sign=<ID>] ... <detail>}. */
    private static final Pattern LINE = Pattern.compile(
            "^(\\S+ \\S+) (\\S+) [0-9a-f-]{36} ([A-Z][A-Za-z]+\\([A-Za-z]+\\)) count=(\\d+) confirmed=(true|false) (?:sign=([A-Za-z]+) )?(.*)$");

    /** One violation line. */
    public static final class Entry {
        public final String player;
        /** The ID of what judged ({@code ReachA}), one of the rule's signs. */
        public final String check;
        public final boolean confirmed;
        public final String line;
        private final String time;

        Entry(String time, String player, String check, boolean confirmed, String line) {
            this.time = time;
            this.player = player;
            this.check = check;
            this.confirmed = confirmed;
            this.line = line;
        }

        /** Wall clock, in milliseconds. */
        public long millis() {
            return LocalDateTime.parse(time.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
    }

    public final List<Entry> entries = new ArrayList<>();

    public static Violations read(Path log) throws IOException {
        Violations v = new Violations();
        if (!Files.exists(log)) {
            return v;
        }
        for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
            Matcher m = LINE.matcher(line);
            if (m.find()) {
                v.entries.add(new Entry(m.group(1), m.group(2), m.group(6) != null ? m.group(6) : Check.parseRule(m.group(3)).id(),
                        m.group(5).equals("true"), line));
            }
        }
        return v;
    }

    /** Violations per check of one player (sorted by check). */
    public Map<String, Integer> byCheck(String player) {
        Map<String, Integer> m = new TreeMap<>();
        for (Entry e : entries) {
            if (e.player.equals(player)) {
                m.merge(e.check, 1, Integer::sum);
            }
        }
        return m;
    }

    public List<Entry> of(String player) {
        List<Entry> l = new ArrayList<>();
        for (Entry e : entries) {
            if (e.player.equals(player)) {
                l.add(e);
            }
        }
        return Collections.unmodifiableList(l);
    }
}
