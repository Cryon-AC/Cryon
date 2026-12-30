package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What Cryon costs a real modern server ({@link ModernServer}): the same players on plain Paper and with the plugin, the
 * CPU of each group of the server's threads and what {@code /ac perf} says of the main thread. Three of four pairs fight
 * ({@link ModernDuelist}); the fourth runs, digs and builds ({@link ModernRunner}). All see most of the others. Runs with
 * {@code -Dlive.scenario=modernperf} (docs/LIVE-TEST.md).
 */
class LiveModernPerfTest {

    /** Between two pairs, and pairs in a row. */
    private static final int PEN = 16;
    private static final int ROW = 6;
    private static final int INSIDE = 13;
    private static final long WARM_UP = 45_000L;

    private final Path dir = Paths.get(System.getProperty("live.dir", "."));
    private final int bots = Integer.getInteger("live.perf.bots", 40);
    private final int seconds = Integer.getInteger("live.perf.seconds", 30);
    private ModernStates states;

    @Test
    void duels() throws Exception {
        if (!"modernperf".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        LivePerfTest.Run with = run(on, true);
        // -Dlive.perf.baseline=false skips the plain-Paper run (profiling the plugin only).
        LivePerfTest.Run without = Boolean.parseBoolean(System.getProperty("live.perf.baseline", "true"))
                ? run(on, false) : new LivePerfTest.Run();
        StringBuilder r = new StringBuilder(String.format(Locale.ROOT, "## Live-ydelse, %s: %d spillere, %d s målt%n%n"
                + "Serverens CPU i ms pr. sekund (1000 = én kerne).%n%n| Tråde | Uden | Med | Forskel |%n|---|---:|---:|---:|%n",
                on, bots, seconds));
        for (Map.Entry<String, Double> e : with.cpu.entrySet()) {
            double a = without.cpu.getOrDefault(e.getKey(), 0.0D);
            r.append(String.format(Locale.ROOT, "| %s | %.0f | %.0f | %+.0f |%n", e.getKey(), a, e.getValue(),
                    e.getValue() - a));
        }
        r.append(String.format(Locale.ROOT, "%nServer thread pr. tick: uden %.2f ms, med %.2f ms; `/ac perf` viser %.2f ms. "
                + "RSS: uden %d MB, med %d MB.%n%n```%n", without.mainMsPerTick(), with.mainMsPerTick(), with.perfMainMs(),
                without.rssMb, with.rssMb));
        for (String line : with.perf) {
            r.append(line).append('\n');
        }
        r.append("```\n");
        Files.write(dir.resolve("live-modernperf-report" + on.suffix() + ".md"),
                r.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(r);
    }

    private LivePerfTest.Run run(ModernServer on, boolean plugin) throws Exception {
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        List<ModernClient> clients = new ArrayList<>();
        List<ModernRunner> players = new ArrayList<>();
        try (TestServer server = on.plain(dir.resolve("modernperf-" + (plugin ? "on" : "off")), cache, java,
                plugin ? Paths.get(System.getProperty("live.plugin")) : null).jvmArg("-Dcryon.modernServer=true")
                .jvmArg("-Dlive.spawn.y=-60").helper(Paths.get(System.getProperty("live.helper")))) {
            server.start(null);
            if (states == null) {
                states = on.states(server, "modernperf-states"); // the helper asks the plugin for them
            }
            for (int i = 0; i < bots; i++) {
                boolean runs = i / 2 % 4 == 3;
                ModernRunner p = runs ? new ModernRunner(LiveModernPhaseTest.DIG_SPEED, i + 1L, ModernRunner.Cheat.NONE)
                        : new ModernDuelist(LiveModernPhaseTest.DIG_SPEED, i + 1L, ModernDuelist.Module.NONE, 5);
                p.region(states, x(i), LiveModernPhaseTest.FROM[1], z(i), INSIDE, LiveModernPhaseTest.HEIGHT, INSIDE);
                players.add(p);
                clients.add(new ModernClient("127.0.0.1", server.port, "ModernPerf" + i, p));
                Thread.sleep(150L);
            }
            Thread.sleep(5000L);
            ready(server, clients);
            for (int i = 0; i < bots; i++) {
                players.get(i).on(true);
                players.get(i).moves(true);
                if (players.get(i) instanceof ModernDuelist) {
                    clients.get(i).fight("ModernPerf" + (i ^ 1));
                }
            }
            Thread.sleep(WARM_UP);
            LivePerfTest.Run run = LivePerfTest.measure(server, seconds, plugin);
            for (ModernClient c : clients) {
                if (c.closed() != null) {
                    System.out.println(c.name + " closed: " + c.closed());
                }
                c.disconnect();
            }
            return run;
        }
    }

    private void ready(TestServer server, List<ModernClient> clients) throws Exception {
        server.command("gamerule block_drops false");
        LiveModernPhaseTest.ready(server, clients, LiveModernPhaseTest.DIG_SPEED);
        int y = LiveModernPhaseTest.FROM[1];
        for (int i = 0; i < bots; i++) {
            ModernClient c = clients.get(i);
            if (i % 2 == 0) {
                server.command("forceload add " + x(i) + " " + z(i) + " " + (x(i) + PEN) + " " + (z(i) + PEN));
                Thread.sleep(300L);
                server.command("fill " + (x(i) - 1) + " " + (y - 1) + " " + (z(i) - 1) + " " + (x(i) + INSIDE) + " "
                        + (y + LiveModernPhaseTest.WALL) + " " + (z(i) + INSIDE) + " stone outline");
            }
            server.command("tp " + c.name + " " + (x(i) + 4.5D + 4 * (i % 2)) + " " + y + " " + (z(i) + INSIDE / 2.0D));
            LiveModernPhaseTest.items(server, c, i / 2 % 4 == 3 ? "diamond_pickaxe" : "diamond_sword");
        }
        Thread.sleep(3000L);
    }

    private static int x(int player) {
        return LiveModernPhaseTest.FROM[0] + PEN * (player / 2 % ROW);
    }

    private static int z(int player) {
        return LiveModernPhaseTest.FROM[2] + PEN * (player / 2 / ROW);
    }
}
