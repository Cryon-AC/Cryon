package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.LagProxy;
import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Walker;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The rules that read the kernel's TCP data, on a real server (docs/checks/backtrack-fakelag.md): the plugin counts the
 * bytes each connection is given and reads from the kernel which of them the bot's machine has acknowledged. A bot that
 * does not handle them for 1.2 s every 4 s fails BlinkG, also when it keeps its own packets back meanwhile; two that do
 * (60 and 12 fps) do not. Nor does one whose connection ends in a proxy ({@link LagProxy}), which acknowledges for it
 * whatever the line behind it loses. A bot that holds every answer from its spawn on fails PingSpoofC: its pings at login
 * prove that its own machine acknowledges.
 * {@code -Dlive.scenario=blinkin}.
 */
class LiveBlinkInTest {

    private static final int SECONDS = 45;
    /** Bots behind a proxy: together they failed BlinkH a dozen times and more when it took the proxy for them. */
    private static final int RELAYED = 6;
    private static final LagProxy.Profile BEHIND = new LagProxy.Profile("80 ms", 40, 25, 1.0D).fastRetransmit();
    private static final List<String> OF_THE_KERNEL = Arrays.asList("BlinkG", "BlinkH", "BacktrackH", "PingSpoofC",
            "PingSpoofD");
    private static final long HELD_NANOS = 150_000_000L;

    @Test
    void blinkIn() throws Exception {
        if (!"blinkin".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Bot cheat = new Bot("BlinkIn", 1L, Cheats.blinkIn(0.5, 0.5, 24, 80));
        Bot walker = new Bot("Walker", 2L, new Walker(60.5, 0.5, 8));
        Bot slow = new Bot("SlowWalker", 3L, new Walker(120.5, 0.5, 8));
        slow.fps = 12;
        List<Bot> legit = new ArrayList<>(Arrays.asList(walker, slow));
        for (int i = 0; i < RELAYED; i++) {
            legit.add(new Bot("Relayed" + i, 4L + i, new Walker(180.5 + 60 * i, 0.5, 8)));
        }
        Bot pingSpoof = new Bot("PingSpoof", 4L + RELAYED, new Walker(180.5 + 60 * RELAYED, 0.5, 8));
        pingSpoof.transactionDelayNanos = HELD_NANOS;
        pingSpoof.keepAliveDelayNanos = HELD_NANOS;
        Bot bothWays = new Bot("BlinkBoth", 5L + RELAYED, Cheats.blink(240.5 + 60 * RELAYED, 0.5, 24, 80, true));
        List<Bot> bots = new ArrayList<>(legit);
        bots.add(0, cheat);
        bots.add(pingSpoof);
        bots.add(bothWays);
        List<LagProxy> proxies = new ArrayList<>();
        try (TestServer server = new TestServer(dir.resolve("server-blinkin"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            // Bots come from this machine, which is no player's address elsewhere.
            server.start("local-network-test: true\n");
            for (int k = 0; k < bots.size(); k++) {
                Bot bot = bots.get(k);
                int port = server.port;
                if (bot.name.startsWith("Relayed")) {
                    proxies.add(new LagProxy(server.port, BEHIND, k));
                    port = proxies.get(proxies.size() - 1).port;
                }
                bot.connect("127.0.0.1", port);
                for (int i = 0; i < 300 && !bot.spawned; i++) {
                    Thread.sleep(100);
                }
                assertTrue(bot.spawned, () -> bot.name + " did not spawn: " + server.tail(30));
                server.command("tp " + bot.name + " " + 60 * k + ".5 4 0.5 0 0");
            }
            // The plugin looks every 5 s whose connection is its own.
            Thread.sleep(7_000);
            bots.forEach(b -> b.go = true);
            Thread.sleep(SECONDS * 1000L);
            bots.forEach(b -> b.go = false);
            server.command("cryon net " + cheat.name);
            server.command("cryon net Relayed0");
            Thread.sleep(2_000);
            bots.forEach(Bot::disconnect);
            server.close();

            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            log.entries.forEach(e -> System.out.println(e.line));
            int holds = SECONDS / 4;
            for (Bot bot : new Bot[]{cheat, bothWays}) {
                long failed = log.of(bot.name).stream().filter(e -> e.check.equals("BlinkG")).count();
                long confirmed = log.of(bot.name).stream().filter(e -> e.check.equals("BlinkG") && e.confirmed).count();
                assertTrue(failed >= holds - 3 && confirmed >= holds - 5, () -> "BlinkG failed " + bot.name + " " + failed
                        + " times in " + holds + " holds, confirmed " + confirmed + ": " + server.tail(30));
            }
            assertTrue(log.byCheck(pingSpoof.name).get("PingSpoofC") != null, () -> pingSpoof.name + " passed PingSpoofC: "
                    + server.tail(30));
            for (Bot bot : legit) {
                for (String check : OF_THE_KERNEL) {
                    assertEquals(null, log.byCheck(bot.name).get(check), bot.name + " failed " + check);
                }
            }
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        } finally {
            proxies.forEach(LagProxy::close);
        }
    }
}
