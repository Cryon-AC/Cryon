package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Cryon's API as another plugin sees it (docs/API.md) on a real server: the helper plugin ({@code LiveApi}) hears of a
 * flying bot's flags and setbacks, exempts it, stops its setbacks and stops its ban. {@code -Dlive.scenario=api}.
 */
class LiveApiTest {

    private static final String BOT = "Fly";

    @Test
    void api() throws Exception {
        if (!"api".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        try (TestServer server = new TestServer(dir.resolve("server-api"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            Bot bot = new Bot(BOT, 0xA91L, Cheats.fly(400.5, 300.5));
            bot.fps = 60;
            bot.connect("127.0.0.1", server.port);
            for (int i = 0; i < 300 && !bot.spawned; i++) {
                Thread.sleep(100);
            }
            assertTrue(bot.spawned, () -> "the bot did not spawn: " + server.tail(30));
            Bot staff = new Bot("Staff1", 77L, new Dummy());
            staff.connect("127.0.0.1", server.port);
            for (int i = 0; i < 300 && !staff.spawned; i++) {
                Thread.sleep(100);
            }
            server.command("op Staff1");
            server.command("tp " + BOT + " 400.5 4 300.5 0 0");
            server.command("effect " + BOT + " 11 100000 255 true");
            show(server);
            Thread.sleep(3000);
            bot.go = true;
            play(server);
            bot.go = false;
            bot.disconnect();
            staff.disconnect();
            alerted(staff.chat);
            server.close();
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    /** Staff saw the flying in plain words, with the technical line as the hover text. */
    private static void alerted(List<String> chat) {
        String alert = null;
        synchronized (chat) {
            for (String json : chat) {
                alert = alert == null && json.contains("% sure") ? json : alert;
            }
        }
        String first = alert;
        System.out.println(first);
        assertTrue(first != null && first.contains("\"hoverEvent\"") && first.contains("For developers: ")
                && first.contains("Movement (PredictionA)"), () -> "alert to staff: " + first);
    }

    private static void play(TestServer server) throws Exception {
        Thread.sleep(8000);
        Seen flying = show(server);
        assertTrue(flying.of("flags") > 0 && flying.of("confirmed") > 0, flying.line);
        assertTrue(flying.of("setbacks") > 0 && flying.of("teleports") > 0, flying.line);
        assertTrue(flying.of("total") >= flying.of("confirmed") && flying.of("ping") >= 0, flying.line);
        assertFalse(flying.line.contains("OFF-THREAD"), flying.line);

        // Exempt: the same flying is neither flagged nor set back. 8 s of it, looked at for 6 of them.
        int from = server.lines();
        server.command("liveapi exempt " + BOT + " Movement 160");
        server.waitFor(Pattern.compile("LIVEAPI exempt true"), 10, from);
        Thread.sleep(1000);
        Seen exempt = show(server);
        Thread.sleep(6000);
        Seen still = show(server);
        for (String count : new String[] {"flags", "setbacks", "teleports", "total"}) {
            assertEquals(exempt.of(count), still.of(count), count + ": " + exempt.line + " / " + still.line);
        }

        // Over, and the plugin stops every setback: flagged again, asked for, never teleported.
        server.command("liveapi stop on");
        Thread.sleep(10_000);
        Seen stopped = show(server);
        assertTrue(stopped.of("flags") > still.of("flags"), stopped.line);
        assertTrue(stopped.of("setbacks") > still.of("setbacks"), stopped.line);
        assertEquals(still.of("teleports"), stopped.of("teleports"), stopped.line);

        // A ban the plugin stops, then the same one it lets through.
        server.command("cryon banwave add " + BOT + " test");
        server.command("cryon banwave run");
        Thread.sleep(1500);
        Seen kept = show(server);
        assertTrue(kept.of("bans") == 1 && kept.of("online") == 1, kept.line);
        server.command("liveapi stop off");
        server.command("cryon banwave add " + BOT + " test");
        server.command("cryon banwave run");
        Thread.sleep(3000);
        Seen banned = show(server);
        assertTrue(banned.of("bans") == 2 && banned.of("online") == 0, banned.line);
    }

    /** What the helper plugin has seen so far. */
    private static Seen show(TestServer server) throws Exception {
        int from = server.lines();
        server.command("liveapi show " + BOT);
        int at = server.waitFor(Pattern.compile("LIVEAPI show"), 20, from);
        Seen seen = new Seen(server.output(at).get(0));
        System.out.println(seen.line);
        return seen;
    }

    private static final class Seen {
        final String line;

        Seen(String line) {
            this.line = line;
        }

        int of(String count) {
            Matcher m = Pattern.compile(" " + count + "=(-?\\d+)").matcher(line);
            assertTrue(m.find(), line);
            return Integer.parseInt(m.group(1));
        }
    }
}
