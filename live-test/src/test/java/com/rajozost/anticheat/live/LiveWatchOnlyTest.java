package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * {@code watch-only} on a real server with auto-ban on: a flying, a reaching and a timer bot are flagged and alerted, and
 * nothing happens to them; {@code /cryon watch} has what Cryon would have done, also after a reload. Turned off, the same
 * flying is set back. {@code -Dlive.scenario=watch}.
 */
class LiveWatchOnlyTest {

    private static final String CONFIG = "watch-only: true\npunishment:\n  auto-ban: true\n";
    private static final int SECONDS = 25;

    private final List<Bot> bots = new ArrayList<>();
    private TestServer server;

    @Test
    void watchOnly() throws Exception {
        if (!"watch".equals(System.getProperty("live.scenario"))) {
            return;
        }
        try (TestServer started = ModernServer.forOldClients("server-watch")) {
            server = started;
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(CONFIG);
            assertTrue(String.join("\n", server.output(0)).contains("WATCH-ONLY is on"), "no word of it in the log");
            watches();
            keepsItsReportOverAReload();
            actsWhenTurnedOff();
            leave();
            server.close();
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private void watches() throws Exception {
        // Op only once the server knows the bot: an unknown name may get the UUID of a real account from Mojang.
        join("Staff1", new Dummy(), "0.5 4 300.5 0 0");
        server.command("op Staff1");
        server.waitFor(Pattern.compile("Opped Staff1|Made Staff1 a server operator"), 20);
        leave();
        server.waitFor(Pattern.compile("Staff1 left the game"), 20);
        Bot staff = join("Staff1", new Dummy(), "0.5 4 300.5 0 0");
        Bot dummy = join("ReachDummy", new Dummy(), "304.5 4 0.5 90 0");
        Bot fly = join("Fly", Cheats.fly(400.5, 300.5), "400.5 4 300.5 0 0");
        Bot reach = join("Reach", Cheats.reach("ReachDummy"), "300.5 4 0.5 -90 0");
        Bot timer = join("Timer", Cheats.timer(500.5, 300.5, 1.3), "500.5 4 300.5 0 0");
        for (String name : new String[] {"Fly", "Reach", "Timer"}) {
            server.command("effect " + name + " 11 100000 255 true");
        }
        server.command("effect ReachDummy 10 100000 4 true");
        settle(fly, reach, timer);
        String before = show();
        int told = teleports(fly, reach, timer);
        int from = server.lines();
        go(fly, reach, timer);
        Thread.sleep(SECONDS * 1000L);
        String log = String.join("\n", server.output(from));
        String after = show();
        assertTrue(of(after, "confirmed") > 0, after + "\n" + log);
        for (String act : new String[] {"setbacks", "teleports", "bans"}) {
            assertEquals(0, of(after, act), act + "\n" + after + "\n" + log);
        }
        assertEquals(of(after, "others") - of(before, "others"),
                teleports(fly, reach, timer) - told,
                "a teleport no Bukkit event told of: " + fly.teleportsReceived + ", " + reach.teleportsReceived + ", "
                        + timer.teleportsReceived + "\n" + log);
        for (Bot bot : new Bot[] {fly, reach, timer, dummy, staff}) {
            assertTrue(bot.connected(), bot.name + " is gone\n" + log);
        }
        assertTrue(dummy.healthLost > 0.0F, "no hit of " + reach.attacksSent + " landed\n" + log);
        String chat = String.join("\n", new ArrayList<>(staff.chat));
        assertTrue(chat.contains("For developers: "), "no alert\n" + chat);
        assertTrue(chat.contains("Watch-only is"), "staff were not told when they joined\n" + chat);
        String report = report();
        System.out.println(report);
        for (String wanted : new String[] {"Fly: .*setback", "Reach: .*refused hit", "Timer: .*dropped extra move"}) {
            assertTrue(Pattern.compile(wanted).matcher(report).find(), wanted + "\n" + report);
        }
        assertTrue(report.contains(" ban"), "auto-ban is on, and nobody would have been banned\n" + report);
        banWave();
    }

    /** Staff cannot run the ban queue by accident. */
    private void banWave() throws Exception {
        server.command("cryon banwave add Fly test");
        server.command("cryon banwave run");
        Thread.sleep(2000);
        String seen = show();
        assertTrue(of(seen, "bans") == 0 && of(seen, "online") == 1, seen);
        server.command("cryon banwave clear");
    }

    private void keepsItsReportOverAReload() throws Exception {
        leave();
        Thread.sleep(1500);
        String before = report();
        int from = server.lines();
        server.command("reload");
        server.waitFor(Pattern.compile("Reload complete"), 60, from);
        assertEquals(before, report());
    }

    private void actsWhenTurnedOff() throws Exception {
        Bot fly = join("Fly", Cheats.fly(400.5, 300.5), "400.5 4 300.5 0 0");
        server.command("effect Fly 11 100000 255 true");
        String before = show();
        int from = server.lines();
        server.command("cryon watch off");
        Thread.sleep(1500);
        go(fly);
        Thread.sleep(8000);
        String after = show();
        String log = String.join("\n", server.output(from));
        assertTrue(of(after, "setbacks") > 0 && of(after, "teleports") > 0, before + "\n" + after + "\n" + log);
    }

    /**
     * Until the server has put none of them back for a second. Right after the tp it does: a client falls slowly until
     * the chunk under it is there, which takes a modern server up to some seconds.
     */
    private static void settle(Bot... bots) throws InterruptedException {
        for (int tries = 0; tries < 20; tries++) {
            int before = teleports(bots);
            Thread.sleep(1000);
            if (tries > 0 && teleports(bots) == before) {
                return;
            }
        }
    }

    private static int teleports(Bot... bots) {
        int all = 0;
        for (Bot bot : bots) {
            all += bot.teleportsReceived;
        }
        return all;
    }

    private static void go(Bot... cheats) {
        for (Bot bot : cheats) {
            bot.go = true;
        }
    }

    private Bot join(String name, Bot.Script script, String place) throws Exception {
        Bot bot = new Bot(name, name.hashCode(), script);
        bot.fps = 60;
        bots.add(bot);
        bot.connect("127.0.0.1", server.port);
        for (int i = 0; i < 300 && !bot.spawned; i++) {
            Thread.sleep(100);
        }
        assertTrue(bot.spawned, () -> name + " did not spawn: " + server.tail(30));
        server.command("tp " + name + " " + place);
        return bot;
    }

    private void leave() {
        bots.forEach(Bot::disconnect);
        bots.clear();
    }

    /** What {@code /cryon watch} says. */
    private String report() throws Exception {
        int from = server.lines();
        server.command("cryon watch");
        // Right after a reload the server may still have a line of its own to say first ("Timings Reset").
        int said = server.waitFor(Pattern.compile("Watch-only is"), 20, from);
        Thread.sleep(500);
        StringBuilder report = new StringBuilder();
        for (String line : server.output(said)) {
            // Without the log's time in front, and what other plugins say meanwhile.
            String text = line.replaceFirst("^\\[[^]]*]:? ?", "");
            if (!text.startsWith("[") || text.startsWith("[Cryon]")) {
                report.append(text).append('\n');
            }
        }
        return report.toString();
    }

    private String show() throws Exception {
        int from = server.lines();
        server.command("liveapi show Fly");
        String line = server.output(server.waitFor(Pattern.compile("LIVEAPI show"), 20, from)).get(0);
        System.out.println(line);
        return line;
    }

    private static int of(String line, String count) {
        Matcher m = Pattern.compile(" " + count + "=(-?\\d+)").matcher(line);
        assertTrue(m.find(), line);
        return Integer.parseInt(m.group(1));
    }
}
