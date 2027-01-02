package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.replay.TraceReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * The recorder (docs/RECORDER.md) on a real server: beside Cryon, whose own recording must say the same of every packet;
 * beside Grim and ViaVersion, whose transactions the recordings hold; and what it costs a crowd.
 * {@code -Dlive.scenario=recorder -Dlive.recorder.phases=cryon,grim,perf -Dlive.soak.bots -Dlive.soak.seconds}.
 */
class LiveRecorderTest {

    /** What only Cryon records, from the server's world or its own work, and what each keyframe repeats. */
    private static final Set<String> CRYON_ONLY = new HashSet<>(Arrays.asList("traceFlag", "digTarget", "digSpeed",
            "serverSlotKnockback", "traceChunk", "socketSample", "statusPing", "joinPing", "serverTransactionWaits",
            "traceEntityView", "traceSelfState", "serverFishSignal", "serverDecoy"));

    private final Path dir = Paths.get(System.getProperty("live.dir"));
    private final Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
    private final Path recorder = Paths.get(System.getProperty("live.recorder", ""));
    private final StringBuilder report = new StringBuilder("## Recorder\n");

    @Test
    void recorder() throws Exception {
        if (!"recorder".equals(System.getProperty("live.scenario"))) {
            return;
        }
        List<String> phases = Arrays.asList(System.getProperty("live.recorder.phases", "cryon,grim").split(","));
        try {
            if (phases.contains("cryon")) {
                besideCryon();
            }
            if (phases.contains("grim")) {
                besideGrim();
            }
            if (phases.contains("perf")) {
                cost();
            }
        } finally {
            Files.write(dir.resolve("live-recorder-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println(report);
        }
    }

    private static Path java(String property) {
        return Paths.get(System.getProperty(property, Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
    }

    private static Path folder(TestServer server) {
        return server.dir.resolve("plugins").resolve("CryonRecorder").resolve("recordings");
    }

    private void besideCryon() throws Exception {
        try (TestServer server = new TestServer(dir.resolve("server-recorder-cryon"), cache, java("live.java"),
                Paths.get(System.getProperty("live.plugin")))) {
            server.also(recorder).helper(Paths.get(System.getProperty("live.helper")));
            // Watch-only: no baits or probes of its own, which it leaves out of its recording.
            server.start("watch-only: true\nrecording:\n  enabled: true\n");
            turnOn(server);
            try (Crowd crowd = new Crowd(server, "Pair", 4).fight()) {
                Thread.sleep(15_000);
                assertTrue(crowd.gone().isEmpty(), () -> crowd.gone().toString());
            }
            Thread.sleep(2000);
            server.close();
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
            // Both name the player's entity id, the only thing the two pseudonyms share.
            List<List<String>> cryon = events(server.dataFolder().resolve("recordings"));
            List<List<String>> own = events(folder(server));
            assertEquals(4, own.size());
            for (List<String> mine : own) {
                String join = self(mine);
                List<String> theirs = cryon.stream().filter(t -> self(t).equals(join)).findFirst()
                        .orElseThrow(() -> new AssertionError("Cryon has no " + join));
                same(theirs, mine);
            }
        }
    }

    private static String self(List<String> events) {
        return events.stream().filter(e -> e.startsWith("serverJoinGame")).findFirst().orElse("");
    }

    /** From the last teleport, into the arena, to the end of the shorter one, record for record. */
    private void same(List<String> cryon, List<String> own) {
        List<String> a = afterJoin(cryon);
        List<String> b = afterJoin(own);
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            if (!a.get(i).equals(b.get(i))) {
                int from = Math.max(0, i - 3);
                throw new AssertionError("record " + i + " of " + n + "\nCryon    "
                        + a.subList(from, Math.min(a.size(), i + 6)) + "\nrecorder " + b.subList(from, Math.min(b.size(), i + 6)));
            }
        }
        assertTrue(n > 2000 && b.size() > a.size() * 9 / 10, a.size() + " records in Cryon's, " + b.size());
        report.append("\nBeside Cryon: ").append(n).append(" records, all the same");
    }

    /** Cryon sees the join from another moment on. */
    private static List<String> afterJoin(List<String> events) {
        for (int i = events.size() - 1; i >= 0; i--) {
            if (events.get(i).startsWith("serverPlayerPosLook")) {
                return events.subList(i, events.size());
            }
        }
        return Collections.emptyList();
    }

    private void besideGrim() throws Exception {
        try (TestServer server = new TestServer(dir.resolve("server-recorder-grim"), cache, java("live.java17"), recorder)) {
            server.helper(Paths.get(System.getProperty("live.helper"))).via(cache).grim(cache);
            server.start(null);
            Path private0 = folder(server).resolveSibling("private").resolve("players.yml");
            try (Crowd crowd = new Crowd(server, "Quiet", 2).fight()) {
                Thread.sleep(3000);
                assertEquals(0, files(folder(server)).size(), "off until it is turned on");
                assertFalse(Files.exists(private0));
            }
            turnOn(server);
            try (Crowd crowd = new Crowd(server, "Fight", 6).fight()) {
                Thread.sleep(12_000);
                assertTrue(crowd.gone().isEmpty(), () -> crowd.gone().toString());
                int from = server.lines();
                server.command("livepipe");
                Thread.sleep(500);
                server.output(from).stream().filter(l -> l.contains("cryon-recorder")).findFirst()
                        .ifPresent(l -> report.append("\nPipeline: ").append(l.replaceAll(".*INFO\\]: ", "")));
                // One leaves the list in the middle of a fight.
                server.command("recorder forget Fight5");
                server.waitFor(Pattern.compile("All recordings of Fight5 are deleted"), 10, from);
                server.command("recorder mark Fight0 cheat");
                server.waitFor(Pattern.compile("Fight0 is player-1, marked cheat"), 10, from);
                Thread.sleep(3000);
            }
            Thread.sleep(2000);
            server.command("recorder mark fight1 legit");
            server.command("recorder off");
            server.waitFor(Pattern.compile("Recording fights: .*off"), 10, server.lines() - 3);
            server.close();
            List<String> errors = LiveServerTest.pluginErrors(server.output(0)).stream()
                    .filter(e -> e.contains("rajozost") || e.contains("Recorder")).collect(Collectors.toList());
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
            recordings(server, private0);
        }
    }

    private void recordings(TestServer server, Path private0) throws IOException {
        List<Path> files = files(folder(server));
        assertEquals(5, files.size(), () -> files + "\n" + server.tail(30));
        String marks = new String(Files.readAllBytes(folder(server).resolve("labels.csv")), StandardCharsets.UTF_8);
        assertTrue(marks.matches("player,mark,marked\nplayer-1,cheat,[-0-9]+\nplayer-2,legit,[-0-9]+\n"), marks);
        assertFalse(new String(Files.readAllBytes(private0), StandardCharsets.UTF_8).contains("Fight5"));
        int hits = 0;
        for (Path file : files) {
            byte[] trace = unpacked(file);
            String text = file.getFileName() + new String(trace, StandardCharsets.ISO_8859_1);
            assertFalse(text.contains("Fight") || text.contains("127.0.0.1"), file + " names somebody");
            TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
            assertTrue(reader.playerName().matches("player-[1-5]"), reader.playerName());
            PlayerContext context = new PlayerContext(reader.uuid(), reader.playerName());
            int[] counts = new int[3];
            context.addTickListener((p, nanos) -> counts[0]++);
            context.addAttackListener((p, a) -> counts[1]++);
            reader.replay(context);
            report.append(String.format(Locale.ROOT, "%nBeside Grim: %s: %d ticks, %d hits, %d transactions answered, %d"
                    + " KB, protocol %d", reader.playerName(), counts[0], counts[1], context.latency().ackedSequence(),
                    Files.size(file) / 1024, context.protocol()));
            hits += counts[1];
            assertTrue(counts[0] > 200 && counts[1] > 0, file + ": " + counts[0] + " ticks, " + counts[1] + " hits");
            assertTrue(context.latency().ackedSequence() > 200, "Grim's transactions: " + context.latency().ackedSequence());
            assertEquals(0L, context.latency().anomalyCount(), "answers out of order");
        }
        // One hand may land only a few in these 16 seconds.
        assertTrue(hits > 30, hits + " hits in all");
    }

    /** The same crowd without and with it. */
    private void cost() throws Exception {
        int bots = Integer.getInteger("live.soak.bots", 30);
        int seconds = Integer.getInteger("live.soak.seconds", 25);
        try (TestServer server = new TestServer(dir.resolve("server-recorder-perf"), cache, java("live.java"), recorder)) {
            server.jvmArg("-Dlive.join.delay=0").helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            for (String state : new String[] {"off", "on", "off", "on"}) {
                server.command("recorder " + state);
                try (Crowd crowd = new Crowd(server, "Load", bots).fight()) {
                    Thread.sleep(8000);
                    measure(server, state, bots, seconds);
                    assertTrue(crowd.gone().isEmpty(), () -> crowd.gone().toString());
                }
                Thread.sleep(1500);
            }
        }
    }

    private void measure(TestServer server, String state, int bots, int seconds) throws Exception {
        server.command("liveticks reset");
        long disk = size(folder(server));
        Map<String, Long> t0 = ServerCpu.threads(server.pid());
        Thread.sleep(seconds * 1000L);
        Map<String, Long> t1 = ServerCpu.threads(server.pid());
        int from = server.lines();
        server.command("liveticks");
        String ticks = server.output(server.waitFor(Pattern.compile("LIVETICKS \\d"), 10, from)).get(0);
        report.append(String.format(Locale.ROOT, "%n%d bots, recorder %s: %s; CPU ms/s:", bots, state,
                ticks.replaceFirst(".*LIVETICKS ", "")));
        t1.forEach((group, ticksNow) -> report.append(String.format(Locale.ROOT, " %s %.1f,", group,
                (ticksNow - t0.getOrDefault(group, 0L)) * 1000.0D / ServerCpu.CLOCK_TICKS / seconds)));
        report.append(String.format(Locale.ROOT, " disk %.2f MB, RSS %d MB", (size(folder(server)) - disk) / 1048576.0D,
                ServerCpu.rssMb(server.pid())));
    }

    private static void turnOn(TestServer server) throws Exception {
        int from = server.lines();
        server.command("recorder on");
        server.waitFor(Pattern.compile("Recording fights: .*on"), 10, from);
    }

    private static List<Path> files(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return new ArrayList<>();
        }
        try (Stream<Path> all = Files.list(folder)) {
            return all.filter(f -> f.toString().endsWith(".actrace.gz")).sorted().collect(Collectors.toList());
        }
    }

    private static long size(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return 0L;
        }
        try (Stream<Path> all = Files.list(folder)) {
            return all.mapToLong(f -> f.toFile().length()).sum();
        }
    }

    private static byte[] unpacked(Path file) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                bytes.write(buf, 0, n);
            }
        }
        return bytes.toByteArray();
    }

    /** Each file's records as text, without their times. */
    private static List<List<String>> events(Path folder) throws IOException {
        List<List<String>> out = new ArrayList<>();
        for (Path file : files(folder)) {
            List<String> events = new ArrayList<>();
            ConnectionEvents sink = (ConnectionEvents) Proxy.newProxyInstance(LiveRecorderTest.class.getClassLoader(),
                    new Class<?>[] {ConnectionEvents.class}, (proxy, method, args) -> {
                        if (!CRYON_ONLY.contains(method.getName())) {
                            events.add(method.getName() + Arrays.deepToString(Arrays.copyOfRange(args, 1, args.length)));
                        }
                        return null;
                    });
            new TraceReader(new ByteArrayInputStream(unpacked(file))).replay(sink);
            out.add(events);
        }
        return out;
    }
}
