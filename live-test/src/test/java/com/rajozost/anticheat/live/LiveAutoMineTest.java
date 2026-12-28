package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.WallMiner;
import com.rajozost.anticheat.live.script.MiningBot;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * AutoMineA's bait on a real server: a player and a mining bot, both at the pickaxe's own speed, at a stone wall that
 * grows back. The bot digs the block only its client was shown, the player never does, and no client keeps one. In
 * watch-only mode nobody is shown any.
 * {@code -Dlive.scenario=automine}.
 */
class LiveAutoMineTest {

    /** One {@code /cryon probe} each. It puts the player's next bait off, so the first ones come before it. */
    private static final int ROUNDS = 3;
    private static final int ROUND_SECONDS = 24;
    private static final int PROBE_AT = 16;
    /** In watch-only mode at first: the first bait would come within a few of these. */
    private static final int WATCH_SECONDS = 16;
    /** Shorter than either needs for the whole wall; the bot has dug the blocks nearer than a bait well before. */
    private static final int GROWS_EVERY = 10;
    /** The bot's wall is this far from the hand's. */
    private static final int APART = 60;
    /** Every bait is above this. */
    private static final int WALL_TOP = 6;

    @Test
    void autoMine() throws Exception {
        if (!"automine".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        WallMiner miner = new WallMiner();
        MiningBot miningBot = new MiningBot();
        Bot hand = new Bot("Hand", 1L, miner);
        Bot nuker = new Bot("Nuker", 2L, miningBot);
        List<Bot> bots = Arrays.asList(hand, nuker);
        try (TestServer server = new TestServer(dir.resolve("server-automine"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.start("watch-only: true\n");
            server.command("gamerule doTileDrops false");
            for (int i = 0; i < bots.size(); i++) {
                Bot bot = bots.get(i);
                bot.go = false;
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
                server.command("tp " + bot.name + " " + (i * APART + 0.5D) + " 4 0.5 0 0");
                server.command("give " + bot.name + " diamond_pickaxe");
            }
            Thread.sleep(2_000);
            grow(server);
            Thread.sleep(1_000);
            hand.go = true;
            nuker.go = true;
            watchOnly(server, nuker);
            int from = server.lines();
            for (int round = 0; round < ROUNDS; round++) {
                for (int s = 0; s < ROUND_SECONDS; s++) {
                    if (s == PROBE_AT) {
                        server.command("cryon probe Hand automine");
                        server.command("cryon probe Nuker automine");
                    }
                    if (s % GROWS_EVERY == 0) {
                        grow(server);
                    }
                    Thread.sleep(1_000);
                }
            }
            hand.go = false;
            nuker.go = false;
            Thread.sleep(3_000);
            List<String> probes = server.output(from).stream().filter(l -> l.contains("AutoMine bait on"))
                    .collect(Collectors.toList());
            int left = shownAbove(hand, 0) + shownAbove(nuker, APART);
            bots.forEach(Bot::disconnect);
            server.close();

            probes.forEach(System.out::println);
            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            Map<String, Integer> byHand = log.byCheck("Hand");
            System.out.println("Hand: " + byHand + ", " + miner.broken() + " blocks");
            System.out.println("Nuker: " + log.byCheck("Nuker") + ", " + miningBot.broken() + " blocks");
            for (Violations.Entry e : log.of("Hand")) {
                System.out.println(e.line);
            }
            assertTrue(miner.broken() >= 60 && miningBot.broken() >= 60, "both mine");
            // By hand about 1 in 250 blocks is hit within 0.1 degrees of a middle: one such fail means nothing.
            List<String> flags = log.of("Hand").stream().filter(e -> e.confirmed || !e.check.equals("AutoMineB"))
                    .map(e -> e.line).collect(Collectors.toList());
            assertTrue(flags.isEmpty(), "a legit player: " + flags);
            assertTrue(log.of("Nuker").stream().anyMatch(e -> e.check.equals("AutoMineA")), "the bot takes a bait");
            assertTrue(log.of("Nuker").stream().anyMatch(e -> e.check.equals("AutoMineB") && e.confirmed), "exact aim");
            assertEquals(null, log.byCheck("Nuker").get("NukerB"), "the bait is a block to its client");
            assertTrue(probes.stream().anyMatch(l -> l.contains("Nuker") && l.contains("TAKEN")), probes::toString);
            assertTrue(probes.stream().anyMatch(l -> l.contains("Hand") && l.contains("not taken")), probes::toString);
            assertTrue(probes.stream().noneMatch(l -> l.contains("Hand") && l.contains("TAKEN")), probes::toString);
            assertEquals(0, left, "baits still on a client");
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static void watchOnly(TestServer server, Bot nuker) throws Exception {
        int from = server.lines();
        server.command("cryon probe Nuker automine");
        for (int i = 0; i < WATCH_SECONDS * 10; i++) {
            if (i % (GROWS_EVERY * 10) == 0) {
                grow(server);
            }
            assertEquals(0, shownAbove(nuker, APART), "a bait in watch-only mode");
            Thread.sleep(100);
        }
        assertTrue(server.output(from).stream().anyMatch(l -> l.contains("watch-only is on")), "the probe says why not");
        server.command("cryon watch off");
    }

    /** The holes in both walls close, whatever was dug. */
    private static void grow(TestServer server) throws Exception {
        for (int i = 0; i < 2; i++) {
            int x = i * APART;
            server.command("fill " + (x - 2) + " 4 2 " + (x + 2) + " " + WALL_TOP + " 3 stone 0 replace air");
        }
    }

    /** Blocks above the wall in the client's world, where the server has only air. */
    private static int shownAbove(Bot bot, int x) {
        int n = 0;
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int y = WALL_TOP + 1; y <= WALL_TOP + 6; y++) {
                    n += bot.world.state(x + dx, y, dz) == 0 ? 0 : 1;
                }
            }
        }
        return n;
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
