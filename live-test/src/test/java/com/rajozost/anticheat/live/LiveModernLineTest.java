package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import com.rajozost.anticheat.live.net.LagProxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What a client holds back, on a real modern server ({@code docs/checks/backtrack-fakelag.md}): pairs of players fight, one
 * of each with a module that holds packets or ticks ({@link LineModule}), the other without one on a line of its own
 * kind: far away, with loss, with uploads, or on a machine that hangs. Only the first may fail a check of its line, and
 * must. {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-line-report.md}.
 */
class LiveModernLineTest {

    private static final long SECONDS = Long.getLong("live.line.seconds", 120L);
    /** The rules of the line, as they are named in the log. */
    private static final List<String> LINE = Arrays.asList("Backtrack", "FakeLag", "Blink", "PingSpoof", "TickBase", "Timer");
    /** One of the two walks up to the other at once: the arena is small. */
    private static final int HITS = (int) SECONDS / 4;

    /** A pair's pen, inside its walls. */
    private static final int SIZE = 13;

    private static final class Player {
        final ModernFighter fighter;
        final LineModule module;
        /** Null: nothing stands between it and the server, so the kernel's TCP data is about its own machine. */
        final LagProxy.Profile line;
        /** One of these must flag it; none: it is legit. */
        final List<String> flags;
        int port;
        ModernClient client;

        Player(long seed, LineModule.Way way, LagProxy.Profile line, String... flags) {
            fighter = new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed, false);
            module = way == null ? null : new LineModule(way, seed);
            this.line = line;
            this.flags = Arrays.asList(flags);
        }
    }

    /** Each player fights the one after it. */
    private static Map<String, Player> players(long seed) {
        Map<String, Player> all = new LinkedHashMap<>();
        all.put("FakeLag", new Player(seed, LineModule.Way.FAKELAG, null, "FakeLag", "Blink"));
        all.put("LegitNear", new Player(seed + 1, null, null));
        all.put("Blink", new Player(seed + 2, LineModule.Way.BLINK, null, "Blink", "FakeLag"));
        all.put("LegitFar", new Player(seed + 3, null, new LagProxy.Profile("far", 90, 30, 0.0D)));
        all.put("Backtrack", new Player(seed + 4, LineModule.Way.BACKTRACK, null, "Backtrack"));
        all.put("LegitLoss", new Player(seed + 5, null, new LagProxy.Profile("loss", 25, 10, 1.0D).fastRetransmit()));
        all.put("PingSpoof", new Player(seed + 6, LineModule.Way.PINGSPOOF, null, "PingSpoof"));
        all.put("LegitUpload", new Player(seed + 7, null, new LagProxy.Profile("upload", 20, 8, 0.0D).uploads(20, 5, 120)));
        all.put("TickBase", new Player(seed + 8, LineModule.Way.TICKBASE, null, "TickBase", "Timer"));
        all.put("LegitHangs", new Player(seed + 9, LineModule.Way.HITCHES, null));
        return all;
    }

    @Test
    void whatIsHeldBack() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        ModernServer on = ModernServer.chosen();
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Tilbageholdte pakker på en moderne server (" + on + ")\n\n");
        Map<String, Player> players = players(Long.getLong("live.line.seed", 1L));
        try (TestServer server = on.in("server-modern-line")) {
            server.start("local-network-test: true\n");
            ModernStates names = on.states(server, "modern-line-states");
            List<LagProxy> lines = new ArrayList<>();
            try {
                for (Player p : players.values()) {
                    if (p.line != null) {
                        lines.add(new LagProxy(server.joinPort(), p.line, lines.size() + 1L));
                        p.port = lines.get(lines.size() - 1).port;
                    } else {
                        p.port = server.joinPort();
                    }
                }
                fight(server, names, players, problems);
            } finally {
                for (LagProxy line : lines) {
                    line.close();
                }
            }
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
            flags(Violations.read(server.dataFolder().resolve("violations.log")), players, problems, report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-line-report" + on.suffix() + ".md"),
                report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void fight(TestServer server, ModernStates states, Map<String, Player> players, List<String> problems) throws Exception {
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, Player> e : players.entrySet()) {
            Player p = e.getValue();
            int[] pen = pen(clients.size() / 2);
            p.fighter.region(states, pen[0], pen[1], pen[2], SIZE, LiveModernPhaseTest.HEIGHT, SIZE);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            p.client = new ModernClient("127.0.0.1", p.port, e.getKey(), p.fighter);
            if (p.module != null) {
                p.client.line(p.module);
            }
            clients.add(p.client);
        }
        Thread.sleep(5000L);
        LiveModernPhaseTest.ready(server, clients, LiveModernPhaseTest.DIG_SPEED);
        server.command("gamerule block_drops false");
        for (int i = 0; i < clients.size(); i++) {
            int[] pen = pen(i / 2);
            if (i % 2 == 0) {
                int[] far = {pen[0] + SIZE, pen[1] + LiveModernPhaseTest.WALL, pen[2] + SIZE};
                server.command("forceload add " + pen[0] + " " + pen[2] + " " + far[0] + " " + far[2]);
                Thread.sleep(500L);
                server.command("fill " + (pen[0] - 1) + " " + (pen[1] - 1) + " " + (pen[2] - 1) + " " + far[0] + " " + far[1]
                        + " " + far[2] + " stone outline");
            }
            server.command("tp " + clients.get(i).name + " " + (pen[0] + 4 + 4 * (i % 2) + 0.5D) + " " + pen[1] + " "
                    + (pen[2] + SIZE / 2 + 0.5D));
            LiveModernPhaseTest.items(server, clients.get(i));
        }
        Thread.sleep(3000L);
        // Fights and rests by turns: a line shows what it is while nobody fights.
        for (long s = 0; s < SECONDS; s += 30) {
            on(players, clients, true);
            Thread.sleep(20_000L);
            on(players, clients, false);
            Thread.sleep(10_000L);
        }
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(c.name + " lost its connection: " + c.closed());
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
    }

    private static int[] pen(int pair) {
        int[] from = LiveModernPhaseTest.FROM;
        return new int[] {from[0] + 64 * pair, from[1], from[2]};
    }

    private static void on(Map<String, Player> players, List<ModernClient> clients, boolean fight) {
        int i = 0;
        for (Player p : players.values()) {
            p.client.fight(fight ? clients.get(i ^ 1).name : null);
            p.fighter.on(fight);
            if (p.module != null) {
                p.module.on(fight || p.flags.isEmpty());
            }
            i++;
        }
    }

    private static void flags(Violations v, Map<String, Player> players, List<String> problems, StringBuilder report) {
        for (Map.Entry<String, Player> e : players.entrySet()) {
            String name = e.getKey();
            Player p = e.getValue();
            report.append("- ").append(name).append(p.line == null ? "" : " (" + p.line + ")").append(": ").append(p.fighter.open()).append(" slag");
            if (p.module != null) {
                report.append(", holdt igen ").append(p.module.holds()).append(" gange");
            }
            report.append(": ").append(v.byCheck(name)).append('\n');
            if (p.fighter.open() < HITS) {
                problems.add(name + " hardly fought: " + p.fighter.open() + " hits");
            }
            boolean caught = false;
            for (Violations.Entry flag : v.of(name)) {
                boolean line = LINE.stream().anyMatch(flag.check::startsWith);
                boolean confirmed = flag.line.contains("confirmed=true");
                caught |= confirmed && p.flags.stream().anyMatch(flag.check::startsWith);
                // One failure says nothing of a player.
                if (confirmed && line && p.flags.isEmpty()) {
                    problems.add("legit client flagged: " + flag.line);
                }
            }
            if (!p.flags.isEmpty() && !caught) {
                problems.add(name + " should be flagged by one of " + p.flags + ": " + v.byCheck(name));
            }
        }
    }
}
