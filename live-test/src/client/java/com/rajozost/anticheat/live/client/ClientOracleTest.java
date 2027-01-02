package com.rajozost.anticheat.live.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every release's real client against the movement engine and against PredictionA (docs/PHYSICS-ORACLE.md), each in a
 * JVM of its own.
 * {@code -Doracle.java21} and {@code -Doracle.java25}: the Java they run on; {@code -Doracle.releases}: only those that
 * match; {@code -Doracle.only}, {@code .seeds}, {@code .ticks} go on to {@link ClientOracle}.
 */
class ClientOracleTest {

    /** Of a scene's ticks the engine may leave this part unjudged, and where the server puts blocks into the player. */
    private static final double UNCERTAIN = 0.05D;
    private static final double UNCERTAIN_PLACED = 0.15D;
    /** Up to 1.18.1 a player held by a corner keeps a motion that shows nowhere ({@code Protocols.cornerKeepsX}). */
    private static final double UNCERTAIN_IN_CORNERS = 0.25D;
    /**
     * And PredictionA has to judge this part of them. A client before 1.21.2 does not say when a tick ends: one that moves
     * slowly along walls may have run another in between, from which it would have met them elsewhere. Least in the
     * shaft, where each click's answer may have put it back too (0.51 to 0.81 over 40 seeds).
     */
    private static final double JUDGED = 0.75D;
    private static final double JUDGED_WITHOUT_ENDS = 0.4D;
    /**
     * Up to 1.18.1 such a tick may be a move of 0.03: under a low ceiling it hides on which side of a wall (0.16 to 0.39
     * over 80 seeds).
     */
    private static final double JUDGED_LEFT_OUT = 0.1D;
    /**
     * And in the shaft two ticks of three begin or end in a corner, which keeps a motion that shows nowhere (0.10 to
     * 0.30). Of those the height alone is judged, and the client that climbs a fiftieth faster there ({@link Cheats}) has
     * to be caught.
     */
    private static final double JUDGED_IN_SHAFT = 0.05D;
    private static final String SHAFT = "shaft";
    /**
     * Of its clicks and digs. The server's turns take the look off the block it digs, so many digs end and begin in just
     * those ticks, whose look is not known.
     */
    private static final double CLICKS_JUDGED = 0.6D;
    /** Of the blocks it broke; the last of a run may still be on the line. */
    private static final double BREAKS_JUDGED = 0.95D;
    /** Of the moves of its boats and mounts, all scenes together: some hold them among blocks that are not judged. */
    private static final double RIDES_JUDGED = 0.6D;

    private static final Path WORK = Paths.get(System.getProperty("oracle.work", "build/oracle/client"));
    private static final Map<String, String> ROWS = new TreeMap<>();

    @TestFactory
    Stream<DynamicTest> everyReleaseMovesAsTheEngineSays() {
        String only = System.getProperty("oracle.releases", ".*");
        List<ClientRelease> releases = Stream.of(ClientRelease.values()).filter(r -> r.id().matches(only)).toList();
        Assertions.assertFalse(releases.isEmpty(), "no release matches " + only);
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors()
                - 1));
        List<DynamicTest> tests = new ArrayList<>();
        for (ClientRelease release : releases) {
            Future<List<String>> output = pool.submit(() -> play(release));
            tests.add(DynamicTest.dynamicTest(release.id(), () -> judge(release, output.get())));
        }
        // Every client before the first server Cryon runs on is compared with that one. They come last: both have played.
        int server = (int) releases.stream().filter(r -> r.compareTo(ClientRelease.V1_20_6) < 0).count();
        for (int i = Math.max(1, server); i < releases.size(); i++) {
            for (int older = i == server ? 0 : i - 1; older < i; older++) {
                tests.add(blocks(releases.get(older).id(), releases.get(i).id()));
            }
        }
        pool.shutdown();
        return tests.stream();
    }

    private static DynamicTest blocks(String older, String newer) {
        return DynamicTest.dynamicTest("blocks of " + older + " and " + newer, () -> Assertions.assertEquals(Map.of(),
                ReleaseBlocks.different(WORK.resolve(older).resolve(ReleaseBlocks.FILE),
                        WORK.resolve(newer).resolve(ReleaseBlocks.FILE))));
    }

    private static List<String> play(ClientRelease release) throws IOException, InterruptedException {
        String java = System.getProperty("oracle.java" + release.java);
        Assertions.assertNotNull(java, "-Doracle.java" + release.java + " is needed for " + release.id());
        Path files = Paths.get(System.getProperty("oracle.jars", "build/oracle/jars"))
                .resolve("client-" + release.id());
        release.download(files);
        Path dir = Files.createDirectories(WORK.resolve(release.id()));
        List<String> command = new ArrayList<>(List.of(java, "-Xmx1g", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=4",
                // The loader's hollow classes keep their real supertypes, which the verifier would load as well.
                "-XX:+UnlockDiagnosticVMOptions", "-XX:-BytecodeVerificationRemote",
                "-cp", System.getProperty("java.class.path")));
        for (String key : new String[] {"oracle.only", "oracle.seed", "oracle.first", "oracle.seeds", "oracle.ticks",
                "oracle.lateSneaks", "oracle.ridesOnly"}) {
            if (System.getProperty(key) != null) {
                command.add("-D" + key + "=" + System.getProperty(key));
            }
        }
        command.addAll(List.of(ClientOracle.class.getName(), release.id(), files.toAbsolutePath().toString()));
        Path log = dir.resolve("output.txt");
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        int code = process.waitFor();
        List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
        Assertions.assertEquals(0, code, () -> release.id() + " ended early, see " + log + "\n" + String.join("\n",
                lines.subList(Math.max(0, lines.size() - 30), lines.size())));
        return lines;
    }

    /** What one release's lines say, added up. */
    private static final class Played {
        final List<String> wrong = new ArrayList<>();
        boolean compared;
        int scenes;
        int ticks;
        int uncertain;
        long sent;
        long judged;
        long clicks;
        long clicksJudged;
        long broken;
        long timed;
        long ridden;
        long riddenJudged;
        long jumps;
        /** {@link #JUDGED}. */
        private final double least;
        /** {@link #UNCERTAIN}. */
        private final double most;

        Played(ClientRelease release) {
            least = release.compareTo(ClientRelease.V1_17_1) <= 0 ? JUDGED_LEFT_OUT
                    : release.compareTo(ClientRelease.V1_21_1) <= 0 ? JUDGED_WITHOUT_ENDS : JUDGED;
            most = release.compareTo(ClientRelease.V1_17_1) <= 0 ? UNCERTAIN_IN_CORNERS : UNCERTAIN;
        }

        /** {@link ClientOracle#RESULT}: the engine's moves against the client's. */
        void engine(List<String> lines, int at) {
            String[] r = lines.get(at).split(" ");
            int played = Integer.parseInt(r[3]);
            int unjudged = Integer.parseInt(r[7]);
            scenes++;
            ticks += played;
            uncertain += unjudged;
            double open = r[1].equals("placed") ? Math.max(most, UNCERTAIN_PLACED) : most;
            if (Integer.parseInt(r[5]) > 0 || unjudged > open * played) {
                wrong(lines, at);
            }
        }

        /** {@link ClientOracle#JUDGED}: PredictionA and the checks of its clicks on what the client sent. */
        void check(List<String> lines, int at) {
            String[] r = lines.get(at).split(" ", 16);
            long played = Long.parseLong(r[3]);
            long seen = Long.parseLong(r[5]);
            long clicked = Long.parseLong(r[7]);
            long picked = Long.parseLong(r[9]);
            sent += played;
            judged += seen;
            clicks += clicked;
            clicksJudged += picked;
            broken += Long.parseLong(r[11]);
            timed += Long.parseLong(r[13]);
            double share = least == JUDGED_LEFT_OUT && r[1].equals(SHAFT) ? JUDGED_IN_SHAFT : least;
            if (!r[15].equals("{}") || seen < share * played || picked < CLICKS_JUDGED * clicked) {
                wrong(lines, at);
            }
        }

        /** {@link ClientOracle#RIDDEN}: VehicleA-C and HorseJumpA on what it sent of its boat or mount. */
        void ride(List<String> lines, int at) {
            String[] r = lines.get(at).split(" ", 13);
            ridden += Long.parseLong(r[4]);
            riddenJudged += Long.parseLong(r[6]);
            jumps += Long.parseLong(r[10]);
            if (!r[12].equals("{}")) {
                wrong(lines, at);
            }
        }

        /** {@link ClientOracle#LOOKALIKE}: the plugin's items that are others than they look. */
        void lookalike(String line) {
            compared = true;
            if (!line.equals(ClientOracle.LOOKALIKE + Lookalikes.SAME)) {
                wrong.add(line);
            }
        }

        /** {@link ClientOracle#UNSEEN}: the plugin's invisible player. */
        void unseen(String line) {
            compared = true;
            if (!line.equals(ClientOracle.UNSEEN + Unseen.SAME)) {
                wrong.add(line);
            }
        }

        private void wrong(List<String> lines, int at) {
            wrong.add(lines.get(at));
            for (int k = at + 1; k < lines.size() && lines.get(k).startsWith(ClientOracle.EXAMPLE); k++) {
                wrong.add("  " + lines.get(k).replace(" // ", "\n    "));
            }
        }
    }

    private static void judge(ClientRelease release, List<String> lines) {
        Played p = new Played(release);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            p.compared |= line.startsWith(ArenaClient.PLAYED) || line.startsWith("caught ");
            if (line.startsWith(ClientOracle.MISSED)) {
                p.wrong.add("not caught: " + line);
            } else if (line.startsWith(ClientOracle.LOOKALIKE)) {
                p.lookalike(line);
            } else if (line.startsWith(ClientOracle.UNSEEN)) {
                p.unseen(line);
            } else if (line.startsWith(ClientOracle.RESULT)) {
                p.engine(lines, i);
            } else if (line.startsWith(ClientOracle.JUDGED)) {
                p.check(lines, i);
            } else if (line.startsWith(ClientOracle.RIDDEN)) {
                p.ride(lines, i);
            }
        }
        if (p.riddenJudged < RIDES_JUDGED * p.ridden && System.getProperty("oracle.only") == null) {
            p.wrong.add("only " + p.riddenJudged + " of " + p.ridden + " moves of boats and mounts judged");
        }
        if (p.riddenJudged > 0 && p.jumps == 0) {
            p.wrong.add("no jump of a mount judged");
        }
        if (p.timed < BREAKS_JUDGED * p.broken) {
            p.wrong.add("FastBreakA timed " + p.timed + " of " + p.broken + " broken blocks");
        }
        ROWS.put(release.id(), String.format(Locale.ROOT, "| %s | %d | %d | %d | %.1f %% | %.1f %% | %d of %d | %d of %d | %s |",
                release.id(),
                p.scenes, p.ticks, p.uncertain, p.sent == 0 ? 0.0D : 100.0D * p.judged / p.sent,
                p.clicks == 0 ? 0.0D : 100.0D * p.clicksJudged / p.clicks, p.timed, p.broken, p.riddenJudged, p.ridden,
                p.wrong.isEmpty() ? "0" : "**see the log**"));
        Assertions.assertTrue(p.scenes > 0 || p.compared, release.id() + " played no scene");
        Assertions.assertTrue(p.wrong.isEmpty(), () -> release.id() + ":\n" + String.join("\n", p.wrong));
    }

    @AfterAll
    static void report() throws IOException {
        List<String> lines = new ArrayList<>(List.of("### Real clients against the movement engine", "",
                "| Client | Scenes | Ticks | Not vouched for | Judged by PredictionA | Clicks judged | Breaks timed"
                + " | Rides judged | Different or flagged |", "|---|---|---|---|---|---|---|---|---|"));
        lines.addAll(ROWS.values());
        Path report = Paths.get(System.getProperty("oracle.report", "build/oracle/client-oracle-report.md"));
        Files.createDirectories(report.toAbsolutePath().getParent());
        Files.write(report, lines, StandardCharsets.UTF_8);
    }
}
