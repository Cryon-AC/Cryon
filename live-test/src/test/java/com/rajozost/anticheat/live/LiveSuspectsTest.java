package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Fighter;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * {@code mitigation.suspects} on a real server: a KillAura makes a player a suspect, who then turns it off and fights by
 * hand. Its hits are weakened and its knockback is twice as hard (the setting's top), and no check takes the harder
 * knockback for a cheat. The honest player it fights is no suspect. {@code -Dlive.scenario=suspects}.
 */
class LiveSuspectsTest {

    private static final Pattern INFO = Pattern.compile(
            "suspect now: (yes|no); weaker hits (\\d+), harder knockbacks (\\d+)");
    private static final int FIGHT_SECONDS = 40;

    @Test
    void suspects() throws Exception {
        if (!"suspects".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Reformed script = new Reformed();
        Bot suspect = new Bot("Suspect", 1L, script);
        Bot honest = new Bot("Honest", 2L, new Fighter("Suspect"));
        Bot left = new Bot("Left", 3L, new Dummy());
        Bot right = new Bot("Right", 4L, new Dummy());
        List<Bot> bots = Arrays.asList(left, right, honest, suspect);
        try (TestServer server = new TestServer(dir.resolve("server-suspects"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start("mitigation:\n  suspects:\n    enabled: true\n    more-knockback: 100\n");
            for (Bot bot : bots) {
                bot.go = false;
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
                server.command("effect " + bot.name + " 10 100000 4 true");
            }
            server.command("tp Honest 0.5 4 60.5 0 0");
            server.command("tp Left -1.0 4 2.5 180 0");
            server.command("tp Right 2.0 4 2.5 180 0");
            server.command("tp Suspect 0.5 4 0.5 0 0");
            Thread.sleep(3_000);
            suspect.go = true;
            for (int i = 0; i < 60 && !info(server, "Suspect").group(1).equals("yes"); i++) {
                Thread.sleep(500);
            }
            assertEquals("yes", info(server, "Suspect").group(1), () -> server.tail(30));

            script.reformed = true;
            for (Bot dummy : Arrays.asList(left, right)) {
                server.command("tp " + dummy.name + " 60.5 4 60.5 0 0");
            }
            server.command("tp Suspect 0.5 4 0.5 0 0");
            server.command("tp Honest 0.5 4 4.5 180 0");
            Thread.sleep(3_000);
            long fightFrom = System.currentTimeMillis();
            honest.go = true;
            Thread.sleep(FIGHT_SECONDS * 1_000L);
            Matcher suspected = info(server, "Suspect");
            Matcher unsuspected = info(server, "Honest");
            bots.forEach(Bot::disconnect);
            server.close();

            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            List<String> inFight = log.entries.stream().filter(e -> e.millis() >= fightFrom).map(e -> e.line)
                    .collect(Collectors.toList());
            System.out.println("Suspect: " + suspected.group() + ", pushes " + suspect.pushes + ", flags "
                    + log.byCheck("Suspect"));
            System.out.println("Honest: " + unsuspected.group() + ", pushes " + honest.pushes);
            assertTrue(Integer.parseInt(suspected.group(2)) >= 10, suspected::group);
            assertTrue(Integer.parseInt(suspected.group(3)) >= 10, suspected::group);
            assertTrue(weakest(suspect) > weakest(honest) * 1.5D, "the client got the harder push");
            assertEquals("no", unsuspected.group(1));
            assertEquals("0", unsuspected.group(2));
            assertEquals("0", unsuspected.group(3));
            assertTrue(inFight.isEmpty(), () -> String.join("\n", inFight));
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    /** A KillAura on two players, until it is turned off. */
    private static final class Reformed implements Bot.Script {
        private final Bot.Script aura = Cheats.multiAura("Left", "Right");
        private final Fighter hand = new Fighter("Honest");
        private volatile boolean reformed;

        @Override
        public void start(Bot b) {
            aura.start(b);
            hand.start(b);
        }

        @Override
        public void tick(Bot b) {
            (reformed ? hand : aura).tick(b);
        }
    }

    private static double weakest(Bot bot) {
        return bot.pushes.stream().mapToDouble(Double::doubleValue).min().orElse(0.0D);
    }

    private static Matcher info(TestServer server, String player) throws Exception {
        int from = server.lines();
        server.command("cryon info " + player);
        int line = server.waitFor(INFO, 20, from);
        Matcher m = INFO.matcher(server.output(line).get(0));
        assertTrue(m.find(), () -> server.tail(10));
        return m;
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
