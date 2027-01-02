package com.rajozost.anticheat.replay;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A folder of recordings through every check, as one short list: which rules flag, on whom, where in which file, and on how
 * much play. {@code ./gradlew :replay:recordings -Drecordings=<folder> [-Drecordings.legit=<players>]
 * [-Drecordings.cheat=<players>] [-Drecordings.out=<file>]}. See docs/RECORDING.md.
 */
final class RecordingReport {

    /** What is known of whoever played; each has its own list, since a flag means something else in each. */
    enum Group {
        LEGIT("Legit players", "Every flag here is a false flag."),
        UNKNOWN("Unlabelled players", "Nobody has said whether they cheated: a flag is a false flag or a catch."),
        CHEAT("Cheating players", "A flag here is a catch, unless it names another cheat than the one used.");

        final String title;
        final String meaning;

        Group(String title, String meaning) {
            this.title = title;
            this.meaning = meaning;
        }
    }

    final Map<Group, List<RecordingReplay>> groups = new EnumMap<>(Group.class);
    /** Files no replay came of, each with the reason. */
    final List<String> unread = new ArrayList<>();
    /** Files left out because another one holds the same recording. */
    int copies;
    private final File root;
    private final Set<String> legit;
    private final Set<String> cheat;
    private final Map<String, String> pseudonyms = new HashMap<>();

    /** {@code legit}, {@code cheat}: names in the recordings, or {@code *} for everyone nothing else is said of. */
    RecordingReport(File root, Collection<String> legit, Collection<String> cheat) {
        this.root = root;
        this.legit = new HashSet<>(legit);
        this.cheat = new HashSet<>(cheat);
    }

    public static void main(String[] args) throws IOException {
        String in = System.getProperty("recordings");
        if (in == null) {
            throw new IllegalArgumentException("give a folder: -Drecordings=<absolute path>");
        }
        RecordingReport report = new RecordingReport(new File(in), players("recordings.legit"),
                players("recordings.cheat"));
        report.replay();
        String text = new RecordingText(report).toString();
        System.out.println(text);
        File out = new File(System.getProperty("recordings.out", "build/recordings-report.md")).getAbsoluteFile();
        out.getParentFile().mkdirs();
        try (PrintWriter w = new PrintWriter(out, "UTF-8")) {
            w.print(text);
        }
        System.out.println("report: " + out);
    }

    private static List<String> players(String property) {
        return Arrays.stream(System.getProperty(property, "").split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    /** What staff marked beside the recordings: {@code labels.csv} of the recorder (docs/RECORDER.md). */
    private void readMarks() throws IOException {
        File marks = new File(root, "labels.csv");
        if (!marks.isFile()) {
            return;
        }
        for (String line : Files.readAllLines(marks.toPath(), StandardCharsets.UTF_8)) {
            String[] f = line.split(",");
            if (f.length >= 2 && f[1].equals("cheat")) {
                cheat.add(f[0]);
            } else if (f.length >= 2 && f[1].equals("legit")) {
                legit.add(f[0]);
            }
        }
    }

    /** Reads and replays every recording, on all cores. */
    void replay() throws IOException {
        readMarks();
        Set<Long> seen = new HashSet<>();
        for (Object result : TraceFile.list(root).parallelStream().map(RecordingReport::replay)
                .collect(Collectors.toList())) {
            if (!(result instanceof RecordingReplay)) {
                unread.add((String) result);
                continue;
            }
            RecordingReplay r = (RecordingReplay) result;
            if (!seen.add(r.trace.fingerprint)) {
                copies++;
                continue;
            }
            // A Minecraft name has no dash, a pseudonym has one.
            String name = r.trace.player;
            if (!pseudonyms.containsKey(name)) {
                pseudonyms.put(name, name.indexOf('-') >= 0 ? name : "tester" + (pseudonyms.size() + 1));
            }
            groups.computeIfAbsent(group(r.trace), g -> new ArrayList<>()).add(r);
        }
    }

    /** The replay, or a line on why there is none: one broken file must not cost the others their answer. */
    private static Object replay(File file) {
        try {
            return RecordingReplay.run(TraceFile.read(file));
        } catch (IOException | RuntimeException e) {
            return file.getName() + ": " + e;
        }
    }

    /** By the lists given, else by the file name as testers write it: {@code (legit-...)}, {@code (cheat-...)}. */
    private Group group(TraceFile trace) {
        String file = trace.file.getName().toLowerCase(Locale.ROOT);
        if (cheat.contains(trace.player) || file.contains("cheat")) {
            return Group.CHEAT;
        }
        if (legit.contains(trace.player) || file.matches("\\W*(synthetic-)?legit.*")) {
            return Group.LEGIT;
        }
        return cheat.contains("*") ? Group.CHEAT : legit.contains("*") ? Group.LEGIT : Group.UNKNOWN;
    }

    /** Never the account name: a report is passed on more easily than a recording. */
    String player(RecordingReplay r) {
        return pseudonyms.get(r.trace.player);
    }

    /** The file's path in the folder, without the account name that {@code /cryon trace} puts in it. */
    String file(RecordingReplay r) {
        String path = root.isDirectory() ? root.toPath().relativize(r.trace.file.toPath()).toString()
                : r.trace.file.getName();
        String name = r.trace.player;
        return name.isEmpty() || name.indexOf('-') >= 0 ? path
                : path.replaceAll("(?i)" + java.util.regex.Pattern.quote(name), player(r));
    }
}
