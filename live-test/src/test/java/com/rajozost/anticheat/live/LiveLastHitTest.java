package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.WeakestAura;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The last-hit trap (KillAuraL) on a real server: two guards, one killed again and again by a player's hand, one by an
 * aura that goes for the weakest player. The aura is caught, the hand kills its guard as if nothing were there. Then the
 * same two in {@code /cryon probe <player> lasthit}. {@code -Dlive.scenario=lasthit}; {@code -Dlive.lasthit.client=340}
 * (a protocol {@link ModernBot} speaks): both on that release, through ViaVersion on {@code live.java17}.
 */
class LiveLastHitTest {

    private static final int SECONDS = 60;

    @Test
    void lastHit() throws Exception {
        if (!"lasthit".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        int client = Integer.getInteger("live.lasthit.client", 47);
        boolean via = client != 47;
        Path java = Paths.get(System.getProperty(via ? "live.java17" : "live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Bot hand = bot("Hand", 1L, client, new Fighter("GuardOne") {
            @Override
            protected RemotePlayer target(Bot b) {
                return nearest(b);
            }
        });
        Bot aura = bot("Aura", 2L, client, new WeakestAura(!via));
        Bot guardOne = new Bot("GuardOne", 3L, new Dummy());
        Bot guardTwo = new Bot("GuardTwo", 4L, new Dummy());
        List<Bot> bots = Arrays.asList(guardOne, guardTwo, hand, aura);
        try (TestServer server = new TestServer(dir.resolve("server-lasthit"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            if (via) {
                server.via(cache);
            }
            // Only the guards are ops, and vanilla's own permission tells them apart without a permission plugin.
            server.start("last-hit:\n  guard-permissions:\n    - minecraft.command.gamemode\n");
            for (Bot bot : bots) {
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
            }
            for (Bot guard : Arrays.asList(guardOne, guardTwo)) {
                server.command("op " + guard.name);
            }
            for (Bot bot : Arrays.asList(hand, aura)) {
                server.command("cryon lasthit add " + bot.name);
                server.command("give " + bot.name + " wooden_sword");
            }
            server.command("tp Hand 0.5 4 0.5 0 0");
            server.command("tp Aura 60.5 4 0.5 0 0");
            int[] deaths = {-1, -1};
            int[] waits = {0, 0};
            Thread.sleep(500);
            for (int i = 0; i < SECONDS * 4; i++) {
                place(server, guardOne, 0, deaths, hand, waits);
                place(server, guardTwo, 1, deaths, aura, waits);
                Thread.sleep(250);
            }
            // The guards leave, and both are tested with one of their own.
            server.command("tp GuardOne 0.5 4 200.5");
            server.command("tp GuardTwo 0.5 4 200.5");
            server.command("tp Hand 0.5 4 0.5 0 0");
            server.command("tp Aura 60.5 4 0.5 0 0");
            hand.go = true;
            aura.go = true;
            Thread.sleep(2_000);
            int from = server.lines();
            server.command("cryon probe Hand lasthit");
            server.command("cryon probe Aura lasthit");
            Thread.sleep(17_000);
            List<String> probes = server.output(from).stream().filter(l -> l.contains("ast-hit test"))
                    .collect(Collectors.toList());
            bots.forEach(Bot::disconnect);
            server.close();

            List<String> told = guardOne.chat.stream().filter(l -> l.contains("Hand") || l.contains("Aura")
                    || l.contains("Last hit")).collect(Collectors.toList());
            told.forEach(System.out::println);
            probes.forEach(System.out::println);
            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            System.out.println("Hand: " + log.byCheck("Hand") + ", guard died " + guardOne.respawns + " times");
            System.out.println("Aura: " + log.byCheck("Aura") + ", guard died " + guardTwo.respawns + " times");
            assertEquals(null, log.byCheck("Hand").get("KillAuraL"), "a legit player");
            assertTrue(guardOne.respawns >= 3, "the hand kills its guard: " + guardOne.respawns);
            assertTrue(log.of("Aura").stream().anyMatch(e -> e.check.equals("KillAuraL") && e.confirmed), "the aura");
            assertTrue(probes.stream().anyMatch(l -> l.contains("Aura") && l.contains("CAUGHT")
                    && !l.contains("NOT CAUGHT")), probes::toString);
            assertTrue(probes.stream().noneMatch(l -> l.contains("Hand") && l.contains(": CAUGHT")), probes::toString);
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static Bot bot(String name, long seed, int client, Bot.Script script) {
        return client == 47 ? new Bot(name, seed, script) : new ModernBot(name, seed, script, client);
    }

    /**
     * A guard that has just come back stands in front of its player again, who lets it be for three seconds. The player
     * goes back too: a fight that ended more than 20 blocks away left it alone for the rest of the test.
     */
    private static void place(TestServer server, Bot guard, int arena, int[] deaths, Bot player,
                              int[] waits) throws Exception {
        if (guard.respawns != deaths[arena]) {
            deaths[arena] = guard.respawns;
            waits[arena] = 12;
            player.go = false;
            server.command("tp " + player.name + " " + (arena * 60 + 0.5) + " 4 0.5 0 0");
            server.command("tp " + guard.name + " " + (arena * 60 + 0.5) + " 4 3.5 180 0");
            server.command("replaceitem entity " + guard.name + " slot.armor.chest leather_chestplate");
        } else if (waits[arena] > 0) {
            player.go = --waits[arena] == 0;
        }
    }

    private static RemotePlayer nearest(Bot b) {
        RemotePlayer best = null;
        double least = 20.0D; // the other arena is 60 away
        for (RemotePlayer r : b.players()) {
            double d = Math.hypot(r.x - b.p.x, r.z - b.p.z);
            // Nobody walks up to KillAuraP's invisible player.
            if (!r.invisible && d < least && Math.abs(r.y - b.p.y) < 3.0D) {
                least = d;
                best = r;
            }
        }
        return best;
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
