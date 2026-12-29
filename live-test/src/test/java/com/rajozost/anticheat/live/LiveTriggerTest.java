package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.Clicker;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * KillAuraP's trap on a real server: a hand and a triggerbot, each before a player of its own. The triggerbot clicks at the
 * invisible players only its client is shown, the hand does not, no client keeps one, and nobody is shown any in watch-only
 * mode. {@code -Dlive.scenario=trigger}; {@code -Dlive.trigger.client=763} or {@code 769}: both on that
 * release, through ViaVersion on {@code live.java17}.
 */
class LiveTriggerTest {

    private static final int WATCH_SECONDS = 20;
    private static final int SECONDS = Integer.getInteger("live.trigger.seconds", 90);
    private static final int APART = 60;

    @Test
    void trigger() throws Exception {
        if (!"trigger".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        int client = Integer.getInteger("live.trigger.client", 47);
        boolean via = client != 47;
        Path java = Paths.get(System.getProperty(via ? "live.java17" : "live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Clicker person = new Clicker(false);
        Clicker cheat = new Clicker(true);
        Bot hand = bot("Hand", 1L, client, person);
        Bot trigger = bot("Trigger", 2L, client, cheat);
        Bot[] rivals = {new Bot("RivalOne", 3L, new Dummy()), new Bot("RivalTwo", 4L, new Dummy())};
        List<Bot> bots = Arrays.asList(rivals[0], rivals[1], hand, trigger);
        try (TestServer server = new TestServer(dir.resolve("server-trigger"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            if (via) {
                server.via(cache);
            }
            server.start("watch-only: true\n");
            for (Bot bot : bots) {
                bot.go = false;
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
                server.command("effect " + bot.name + " resistance 1000000 255 true");
                server.command("cryon trace " + bot.name); // for whoever reads why the test failed
            }
            for (int i = 0; i < rivals.length; i++) {
                server.command("tp " + rivals[i].name + " " + (i * APART + 0.5D) + " 4 3.0 180 0");
                server.command("tp " + (i == 0 ? hand : trigger).name + " " + (i * APART + 0.5D) + " 4 0.5 0 0");
            }
            Thread.sleep(1_000);
            hand.go = true;
            trigger.go = true;
            Thread.sleep(WATCH_SECONDS * 1000L);
            assertEquals(0, person.shown + cheat.shown, "traps in watch-only mode");
            server.command("cryon watch off");
            Thread.sleep(SECONDS * 1000L);
            hand.go = false;
            trigger.go = false;
            Thread.sleep(1_500);
            int left = person.left + cheat.left;
            bots.forEach(Bot::disconnect);
            server.close();

            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            System.out.println("Hand: " + person.shown + " traps, " + person.taken + " clicked, " + log.byCheck("Hand"));
            System.out.println("Trigger: " + cheat.shown + " traps, " + cheat.taken + " clicked, " + log.byCheck("Trigger"));
            assertTrue(person.shown > 0, "no trap for the hand");
            assertTrue(cheat.taken >= 5, "traps the triggerbot clicked: " + cheat.taken);
            assertEquals(0, left, "traps still on a client");
            // ClientE only tells which release somebody plays.
            List<String> flags = log.of("Hand").stream().filter(e -> !e.check.equals("ClientE")).map(e -> e.line)
                    .collect(Collectors.toList());
            assertTrue(flags.isEmpty(), "a legit player: " + flags);
            assertTrue(log.of("Trigger").stream().anyMatch(e -> e.check.equals("KillAuraP") && e.confirmed), "the triggerbot");
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static Bot bot(String name, long seed, int client, Bot.Script script) {
        return client == 47 ? new Bot(name, seed, script) : new ModernBot(name, seed, script, client);
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
