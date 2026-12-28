package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/** {@link RecordingReport} as Markdown: per group how much play it is, the rules that flagged, and where. */
final class RecordingText {

    /** Flags of one rule at most this far apart are one place. */
    private static final long PLACE_NANOS = 10_000_000_000L;
    /** A file that starts in the middle of a session lacks what the client already had; it has settled by then. */
    private static final long START_NANOS = 10_000_000_000L;
    /** Places listed per rule. */
    private static final int PLACES = 4;

    /** One rule in one group. */
    private static final class Row {
        final String rule;
        int flags;
        int confirmed;
        int serverFlags;
        int serverConfirmed;
        /** The server's flags in recordings the replay does not judge the rule on. */
        int serverOnly;
        int files;
        long fightNanos;
        long onlineNanos;
        final Set<String> players = new HashSet<>();

        Row(String rule) {
            this.rule = rule;
        }
    }

    private final RecordingReport report;
    private final StringBuilder out = new StringBuilder();

    RecordingText(RecordingReport report) {
        this.report = report;
        line("# Recordings");
        line("");
        line("Replayed with this build's checks at their default settings. \"Server\" is what the server flagged itself while"
                + " it recorded, with the build and settings it had. Fighting: the time between attacks on players at most "
                + RecordingReplay.FIGHT_GAP_NANOS / 1_000_000_000L + " s apart. *: replayed on blocks rebuilt from the"
                + " recording, which may be a tick off where a block changes, so a flag the server does not have proves"
                + " nothing. \"Start of the file\": within its first " + START_NANOS / 1_000_000_000L
                + " s and not flagged by the server; a file that starts in the middle of a session lacks what the"
                + " client already had, so look there twice. \"Not replayed\": the server's flags in files the rule"
                + " cannot be judged on.");
        report.groups.forEach(this::group);
        files();
    }

    @Override
    public String toString() {
        return out.toString();
    }

    private void line(String s) {
        out.append(s).append('\n');
    }

    private void group(RecordingReport.Group group, List<RecordingReplay> recordings) {
        Set<String> players = new HashSet<>();
        long online = 0L;
        long fight = 0L;
        int attacks = 0;
        for (RecordingReplay r : recordings) {
            players.add(report.player(r));
            online += r.onlineNanos;
            fight += r.fightNanos;
            attacks += r.attacks;
        }
        line("");
        line("## " + group.title);
        line("");
        line(minutes(fight) + " min of fighting in " + minutes(online) + " min online: " + count(players.size(), "player")
                + ", " + count(recordings.size(), "file") + ", " + count(attacks, "attack") + ". " + group.meaning);
        line("");
        List<Row> rows = rows(recordings);
        int silent = 0;
        List<Row> flagged = new ArrayList<>();
        for (Row row : rows) {
            if (row.flags + row.serverFlags > 0) {
                flagged.add(row);
            } else {
                silent++;
            }
        }
        if (!flagged.isEmpty()) {
            table(flagged);
            line("");
            line("Where:");
            for (Row row : flagged) {
                places(row, recordings);
            }
            line("");
        }
        line(flagged.isEmpty() ? "No flags from the " + silent + " rules judged."
                : "No flags from the other " + silent + " rules judged.");
        notJudged(recordings);
    }

    /** Every rule judged in some recording or flagged by the server, the most flagged first. */
    private static List<Row> rows(List<RecordingReplay> recordings) {
        Map<String, Row> rows = new TreeMap<>();
        for (RecordingReplay r : recordings) {
            for (CheckType rule : r.judged) {
                Row row = rows.computeIfAbsent(rule.id(), Row::new);
                row.files++;
                row.fightNanos += r.fightNanos;
                row.onlineNanos += r.onlineNanos;
            }
            for (RecordingReplay.Flag f : r.flags) {
                Row row = rows.get(f.rule);
                row.flags++;
                row.confirmed += f.confirmed ? 1 : 0;
                row.players.add(r.trace.player);
            }
            for (RecordingReplay.Flag f : r.serverFlags) {
                Row row = rows.computeIfAbsent(f.rule, Row::new);
                row.serverFlags++;
                CheckType type = CheckType.byId(f.rule);
                row.serverOnly += type != null && r.judged.contains(type) ? 0 : 1;
                row.serverConfirmed += f.confirmed ? 1 : 0;
                row.players.add(r.trace.player);
            }
        }
        List<Row> sorted = new ArrayList<>(rows.values());
        sorted.sort(Comparator.comparingInt((Row r) -> r.confirmed).thenComparingInt(r -> r.serverConfirmed)
                .thenComparingInt(r -> r.flags).thenComparingInt(r -> r.serverFlags).reversed());
        return sorted;
    }

    private void table(List<Row> rows) {
        line("| Rule | Flags (confirmed) | Server (confirmed) | Players | Judged on: fighting / online |");
        line("|---|---|---|---|---|");
        for (Row r : rows) {
            line("| " + label(r.rule) + " | "
                    + (r.files == 0 ? "not judged" : r.flags + " (" + r.confirmed + ")") + " | "
                    + r.serverFlags + " (" + r.serverConfirmed + ")"
                    + (r.files > 0 && r.serverOnly > 0 ? ", " + r.serverOnly + " not replayed" : "") + " | " + r.players.size() + " | "
                    + (r.files == 0 ? "-" : minutes(r.fightNanos) + " / " + minutes(r.onlineNanos) + " min") + " |");
        }
    }

    /** A run of one rule's flags in one recording. */
    private static final class Place {
        final RecordingReplay recording;
        final long atNanos;
        final boolean server;
        long lastNanos;
        int flags;
        int confirmed;

        Place(RecordingReplay recording, long atNanos, boolean server) {
            this.recording = recording;
            this.atNanos = atNanos;
            this.server = server;
        }
    }

    /** The worst places of the rule, as many different players as there is room for. */
    private void places(Row row, List<RecordingReplay> recordings) {
        List<Place> places = new ArrayList<>();
        for (RecordingReplay r : recordings) {
            // The server's own only where the replay has none of the rule: most are the same ones.
            if (!collect(row.rule, r, r.flags, false, places)) {
                collect(row.rule, r, r.serverFlags, true, places);
            }
        }
        places.sort(Comparator.comparingInt((Place p) -> p.confirmed).thenComparingInt(p -> p.flags).reversed());
        List<Place> listed = new ArrayList<>();
        Set<String> players = new HashSet<>();
        for (Place p : places) {
            if (listed.size() < PLACES && players.add(p.recording.trace.player)) {
                listed.add(p);
            }
        }
        for (Place p : places) {
            if (listed.size() < PLACES && !listed.contains(p)) {
                listed.add(p);
            }
        }
        for (Place p : listed) {
            line("- " + label(row.rule) + ": " + report.player(p.recording) + " at " + clock(p.atNanos) + " in `"
                    + report.file(p.recording) + "`, " + count(p.flags, "flag") + ", " + p.confirmed + " confirmed"
                    + (p.server ? " (server)" : atStart(p, row.rule) ? " (start of the file)" : ""));
        }
        if (places.size() > listed.size()) {
            line("- " + label(row.rule) + ": " + count(places.size() - listed.size(), "more place"));
        }
    }

    /** Early in the file, and the server that had the whole session flagged nothing. */
    private static boolean atStart(Place p, String rule) {
        return p.atNanos < START_NANOS && p.recording.serverFlags.stream().noneMatch(f -> f.rule.equals(rule));
    }

    private static boolean collect(String rule, RecordingReplay r, List<RecordingReplay.Flag> flags, boolean server,
                                   List<Place> out) {
        Place place = null;
        for (RecordingReplay.Flag f : flags) {
            if (!f.rule.equals(rule)) {
                continue;
            }
            if (place == null || f.atNanos - place.lastNanos > PLACE_NANOS) {
                place = new Place(r, f.atNanos, server);
                out.add(place);
            }
            place.lastNanos = f.atNanos;
            place.flags++;
            place.confirmed += f.confirmed ? 1 : 0;
        }
        return place != null;
    }

    /** With a star when the replay judges it on rebuilt blocks. */
    private static String label(String rule) {
        CheckType type = CheckType.byId(rule);
        return Check.labelOf(rule) + (type != null && RecordingRules.needsBlocks(type) ? "*" : "");
    }

    private void notJudged(List<RecordingReplay> recordings) {
        int replayed = 0;
        int without = 0;
        int newer = 0;
        for (RecordingReplay r : recordings) {
            if (r.skipped == null) {
                replayed++;
                without += r.trace.blocks ? 0 : 1;
                newer += r.trace.blocks && r.trace.script == null ? 1 : 0;
            }
        }
        if (replayed == 0) {
            return;
        }
        line("");
        line("Not judged by the replay, so only the server's own flags count:");
        if (without > 0) {
            line("- without blocks (" + without + " of " + count(replayed, "file") + "; `/cryon record` keeps none): "
                    + rules(RecordingRules::needsBlocks));
        }
        if (newer > 0) {
            line("- blocks not exact enough to judge moves on (" + newer + " of " + count(replayed, "file")
                    + ", mostly 1.9+ clients): " + rules(RecordingRules::needsOwnBlocks));
        }
        line("- in any file: " + rules(RecordingRules::needsServer) + "; off by default: "
                + rules(t -> !CheckConfig.defaults().get(t).enabled));
    }

    private static String rules(Predicate<CheckType> which) {
        // By family in the order of the rules: "WallA, C, D".
        Map<String, StringBuilder> families = new LinkedHashMap<>();
        for (CheckType t : CheckType.values()) {
            if (which.test(t)) {
                StringBuilder b = families.get(t.family());
                if (b == null) {
                    families.put(t.family(), new StringBuilder(t.id()));
                } else {
                    b.append('/').append(t.id().substring(t.family().length()));
                }
            }
        }
        return families.isEmpty() ? "none" : String.join(", ", families.values());
    }

    /** What the lists above lack or have only a part of. */
    private void files() {
        List<String> notes = new ArrayList<>();
        report.groups.values().forEach(recordings -> recordings.forEach(r -> {
            if (r.skipped != null) {
                notes.add("`" + report.file(r) + "`: not replayed, " + r.skipped + "; only the server's own flags count");
            }
            if (r.trace.damage != null) {
                notes.add("`" + report.file(r) + "`: damaged after " + clock(r.onlineNanos) + ", judged up to there");
            }
        }));
        report.unread.forEach(u -> notes.add("not read: " + u));
        if (report.copies > 0) {
            notes.add(count(report.copies, "file") + " left out: the same recording as another file");
        }
        if (notes.isEmpty()) {
            return;
        }
        line("");
        line("## Files");
        line("");
        notes.forEach(n -> line("- " + n));
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    private static String minutes(long nanos) {
        return String.format(Locale.ROOT, "%.1f", nanos / 60e9D);
    }

    private static String clock(long nanos) {
        long s = Math.max(0L, nanos) / 1_000_000_000L;
        return String.format(Locale.ROOT, "%d:%02d", s / 60L, s % 60L);
    }
}
