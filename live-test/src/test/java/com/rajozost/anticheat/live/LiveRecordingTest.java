package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.replay.TraceReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * The constant recording ({@code /cryon record}) on a real server: one player who is on when it starts, one who joins and
 * leaves, one who is on when the server stops. {@code -Dlive.scenario=recording}.
 */
class LiveRecordingTest {

    private static final String[] NAMES = {"StayingBot", "LeavingBot"};

    @Test
    void recording() throws Exception {
        if (!"recording".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        try (TestServer server = new TestServer(dir.resolve("server-recording"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            Path folder = server.dataFolder().resolve("recordings");
            Bot staying = join(server, NAMES[0]);
            Thread.sleep(2000);
            assertFalse(Files.exists(folder), "off by default");
            server.command("cryon record on");
            server.waitFor(Pattern.compile("Recording every player: .*on"), 10);
            Bot leaving = join(server, NAMES[1]);
            Thread.sleep(10_000);
            leaving.disconnect();
            Thread.sleep(2000);
            assertEquals(1, files(folder, ".actrace.gz").size(), "the one who left is finished");
            int from = server.lines();
            server.command("cryon record");
            server.waitFor(Pattern.compile("1 finished files, 1 of at most 2048 MB"), 10, from);
            server.close();
            staying.disconnect();

            List<Path> files = files(folder, ".actrace.gz");
            assertEquals(2, files.size(), () -> files + "\n" + server.tail(30));
            assertEquals(0, files(folder, ".part").size());
            for (Path file : files) {
                check(file);
            }
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static Bot join(TestServer server, String name) throws Exception {
        Bot bot = new Bot(name, name.hashCode(), new Dummy());
        bot.connect("127.0.0.1", server.port);
        for (int i = 0; i < 300 && !bot.spawned; i++) {
            Thread.sleep(100);
        }
        assertTrue(bot.spawned, () -> "the bot did not spawn: " + server.tail(30));
        return bot;
    }

    private static List<Path> files(Path folder, String suffix) throws Exception {
        try (Stream<Path> all = Files.list(folder)) {
            return all.filter(f -> f.toString().endsWith(suffix)).collect(Collectors.toList());
        }
    }

    /** The file replays, holds the session's ticks and names nobody. */
    private static void check(Path file) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                bytes.write(buf, 0, n);
            }
        }
        String text = file.getFileName() + new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1);
        for (String name : NAMES) {
            assertFalse(text.contains(name), file + " names " + name);
        }
        TraceReader reader = new TraceReader(new ByteArrayInputStream(bytes.toByteArray()));
        assertTrue(reader.playerName().matches("player-[0-9a-f]{8}"), reader.playerName());
        PlayerContext context = new PlayerContext(reader.uuid(), reader.playerName());
        int[] ticks = {0};
        context.addTickListener((p, nanos) -> ticks[0]++);
        reader.replay(context);
        System.out.println(file.getFileName() + ": " + ticks[0] + " ticks, " + Files.size(file) + " bytes, last byte "
                + bytes.toByteArray()[bytes.size() - 1]);
        assertTrue(ticks[0] >= 150, "ticks: " + ticks[0]);
        assertTrue(context.latency().ackedSequence() > 0, "transactions answered");
    }
}
