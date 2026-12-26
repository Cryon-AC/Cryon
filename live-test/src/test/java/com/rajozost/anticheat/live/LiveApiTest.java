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
            notCryons(server);
            Thread.sleep(3000);
            bot.go = true;
            play(server);
            bot.go = false;
            bot.disconnect();
            staff.disconnect();
            alerted(staff.chat);
            listed(server);
            server.close();
            server.output(0).stream().filter(l -> l.contains("LIVEAPI other")).forEach(System.out::println);
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    /** Staff saw the flying in plain words, with the technical line as the hover text. */
    private static void alerted(List<String> chat) {
        String alert = null;
        synchronized (chat) {
            for (String json : chat) {
                alert = alert == null && json.contains("For developers: ") ? json : alert;
            }
        }
        String first = alert;
        System.out.println(first);
        assertTrue(first != null && first.contains("\"hoverEvent\"") && !first.contains("% sure")
                && first.contains("Movement (PredictionA)"), () -> "alert to staff: " + first);
    }

    /** {@code /cryon lookup} of a player who has left: the flags with date and time, the ban on top. */
    private static void listed(TestServer server) throws Exception {
        int from = server.lines();
        server.command("cryon lookup " + BOT);
        server.waitFor(Pattern.compile("Flags for " + BOT + " \\(offline\\)"), 20, from);
        server.waitFor(Pattern.compile("\\d\\d/\\d\\d \\d\\d:\\d\\d {2}Fly x\\d+ \\| Movement \\(PredictionA\\)"), 20, from);
        server.output(from).forEach(System.out::println);
    }

    /** A teleport another plugin makes, with a setback's cause, is not counted as Cryon's. */
    private static void notCryons(TestServer server) throws Exception {
        int from = server.lines();
        server.command("liveapi teleport " + BOT);
        Seen made = new Seen(server.output(server.waitFor(Pattern.compile("LIVEAPI teleport"), 20, from)).get(0));
        assertTrue(made.of("others") == 1 && made.of("teleports") == 0, made.line);
    }

    private static void play(TestServer server) throws Exception {
        int from = server.lines();
        Thread.sleep(8000);
        Seen flying = show(server);
        String log = console(server, from);
        assertTrue(flying.of("flags") > 0 && flying.of("confirmed") > 0, log);
        // Every setback was told first, and every one told was made.
        assertTrue(flying.of("setbacks") > 0, log);
        assertEquals(flying.of("setbacks"), flying.of("teleports"), log);
        assertTrue(flying.of("total") >= flying.of("confirmed") && flying.of("ping") >= 0, log);
        assertFalse(flying.line.contains("OFF-THREAD"), log);

        // Exempt: the same flying is neither flagged nor set back. 8 s of it, looked at for 6 of them.
        from = server.lines();
        server.command("liveapi exempt " + BOT + " Movement 160");
        server.waitFor(Pattern.compile("LIVEAPI exempt true"), 10, from);
        Thread.sleep(1000);
        Seen exempt = show(server);
        Thread.sleep(6000);
        Seen still = show(server);
        log = console(server, from);
        for (String count : new String[] {"flags", "setbacks", "teleports", "total"}) {
            assertEquals(exempt.of(count), still.of(count), count + ":\n" + log);
        }

        // Over, and the plugin stops every setback: flagged again, asked for, never teleported.
        from = server.lines();
        server.command("liveapi stop on");
        Thread.sleep(10_000);
        Seen stopped = show(server);
        log = console(server, from);
        assertTrue(stopped.of("flags") > still.of("flags"), log);
        assertTrue(stopped.of("setbacks") > still.of("setbacks"), log);
        assertEquals(still.of("teleports"), stopped.of("teleports"), log);

        // A ban the plugin stops, then the same one it lets through.
        from = server.lines();
        server.command("cryon banwave add " + BOT + " test");
        server.command("cryon banwave run");
        Thread.sleep(1500);
        Seen kept = show(server);
        assertTrue(kept.of("bans") == 1 && kept.of("online") == 1, console(server, from));
        server.command("liveapi stop off");
        server.command("cryon banwave add " + BOT + " test");
        server.command("cryon banwave run");
        Thread.sleep(3000);
        Seen banned = show(server);
        assertTrue(banned.of("bans") == 2 && banned.of("online") == 0, console(server, from));
    }

    /** For the failure's text: the server's console from line {@code from} up to now, the helper's counts last. */
    private static String console(TestServer server, int from) {
        return String.join("\n", server.output(from));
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
