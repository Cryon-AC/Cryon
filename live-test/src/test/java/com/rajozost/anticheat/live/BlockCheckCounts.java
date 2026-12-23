package com.rajozost.anticheat.live;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How much the checks that read the client's blocks judged, per client version, from {@code /ac info <name> verbose}.
 * They judge nothing where the blocks are unknown, so a server that stops following a version's blocks shows neither
 * a flag nor an error: only these counts fall to zero.
 */
final class BlockCheckCounts {
    private static final Pattern HEADER = Pattern.compile("(\\w+) \\(client ");
    /** The last of the lines read here. */
    private static final Pattern LAST = Pattern.compile(" Prediction \\d+ ticks judged");
    private static final Map<String, Pattern> COUNTS = new LinkedHashMap<>();

    static {
        COUNTS.put("PredictionA", Pattern.compile(" Prediction (\\d+) ticks judged"));
        COUNTS.put("SpeedA", Pattern.compile(" SpeedA (\\d+) ticks judged"));
        COUNTS.put("FlyA", Pattern.compile(" FlyA (\\d+) air ticks passed"));
        COUNTS.put("PhaseA", Pattern.compile(" Phase (\\d+) moves checked"));
        COUNTS.put("InteractA", Pattern.compile(" Interact: (\\d+) against blocks"));
    }

    private BlockCheckCounts() {
    }

    /** The console's {@code /ac info <name> verbose} of every bot {@link #counted}, one at a time. */
    static List<String> read(TestServer server, List<LiveHumansTest.Human> humans)
            throws IOException, InterruptedException {
        int from = server.lines();
        for (LiveHumansTest.Human x : humans) {
            if (counted(x) && x.bot.disconnectReason == null) {
                int asked = server.lines();
                server.command("ac info " + x.name + " verbose");
                server.waitFor(LAST, 20, asked);
            }
        }
        return server.output(from);
    }

    /** Legit 1.9+ bots that move. */
    private static boolean counted(LiveHumansTest.Human x) {
        return x.protocol > 47 && x.expected.isEmpty() && !x.behaviour.equals("dummy");
    }

    /**
     * Problems: every version of the 1.9+ legit bots needs at least one judgement a second from each movement check,
     * and one from InteractA where a bot of that version builds. Adds the table to the report.
     */
    static List<String> unjudged(List<LiveHumansTest.Human> humans, List<String> output, long seconds,
                                 StringBuilder report) {
        Map<String, Map<String, Integer>> byName = parse(output);
        Map<Integer, Map<String, Integer>> byVersion = new TreeMap<>();
        List<Integer> builders = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (LiveHumansTest.Human x : humans) {
            if (!counted(x)) {
                continue;
            }
            Map<String, Integer> counts = byName.get(x.name);
            if (counts == null) {
                problems.add(x.name + ": no /ac info output");
                continue;
            }
            Map<String, Integer> sum = byVersion.computeIfAbsent(x.protocol, k -> new LinkedHashMap<>());
            for (String check : COUNTS.keySet()) {
                sum.merge(check, counts.getOrDefault(check, 0), Integer::sum);
            }
            if (x.behaviour.equals("bridge")) {
                builders.add(x.protocol);
            }
        }
        report.append("Domme fra de checks, der læser klientens blokke (1.9+):\n\n| Protokol |");
        for (String check : COUNTS.keySet()) {
            report.append(' ').append(check).append(" |");
        }
        report.append("\n|---|---|---|---|---|---|\n");
        for (Map.Entry<Integer, Map<String, Integer>> version : byVersion.entrySet()) {
            report.append("| ").append(version.getKey()).append(" |");
            for (Map.Entry<String, Integer> count : version.getValue().entrySet()) {
                report.append(' ').append(count.getValue()).append(" |");
                boolean interact = count.getKey().equals("InteractA");
                long least = !interact ? seconds : builders.contains(version.getKey()) ? 1 : 0;
                if (count.getValue() < least) {
                    problems.add(String.format(Locale.ROOT, "%s judged %d times for the protocol %d bots (at least %d):"
                                    + " are the client's blocks followed (Session.followsBlocks)?", count.getKey(),
                            count.getValue(), version.getKey(), least));
                }
            }
            report.append('\n');
        }
        report.append('\n');
        if (byVersion.isEmpty()) {
            problems.add("no 1.9+ bot to count the block-based checks for");
        }
        return problems;
    }

    /** Check counts per player name. */
    static Map<String, Map<String, Integer>> parse(List<String> output) {
        Map<String, Map<String, Integer>> byName = new LinkedHashMap<>();
        Map<String, Integer> current = null;
        for (String raw : output) {
            String line = raw.replaceAll("\u001B\\[[0-9;]*m|\u00A7.", "");
            Matcher header = HEADER.matcher(line);
            if (header.find()) {
                current = new LinkedHashMap<>();
                byName.put(header.group(1), current);
            }
            if (current == null) {
                continue;
            }
            for (Map.Entry<String, Pattern> count : COUNTS.entrySet()) {
                Matcher m = count.getValue().matcher(line);
                if (m.find()) {
                    current.put(count.getKey(), Integer.parseInt(m.group(1)));
                }
            }
        }
        return byName;
    }
}
