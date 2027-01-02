package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Wall on a real Paper 1.21.11 (docs/checks/wall.md): two fights between 1.21.11 clients with lag in the arena of
 * {@link LiveModernPhaseTest}, among blocks that they, their opponents and the server change ({@link ModernFighter}).
 * Three hit only what their crosshair is on, with nothing before it, and may not be flagged by Wall at all; the fourth hits
 * through the blocks too and must be. {@code -Dlive.scenario=modern}; report
 * {@code live-test/build/live/live-modern-wall-report.md}.
 */
class LiveModernWallTest {

    private static final long SECONDS = Long.getLong("live.wall.seconds", 60L);
    /** Hits through a whole block that the cheat needs: a fight by chance in the open goes on, to three times as long. */
    private static final int BEHIND = 40;
    /**
     * Of those of them through a whole block (the edge of another's outline may hide nobody): what the client saw there
     * may be unknown, or its pose; a flag takes two failures.
     */
    private static final double CAUGHT = 0.3D;

    @Test
    void fightsAmongBlocks() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        ModernServer on = ModernServer.chosen();
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Wall på en moderne server (" + on + ")\n\n");
        long seed = Long.getLong("live.wall.seed", 1L);
        Map<String, ModernFighter> fighters = new LinkedHashMap<>();
        fighters.put("LegitNear", new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed, false, true));
        fighters.put("LegitFar", new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed + 1, false, true));
        fighters.put("LegitHit", new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed + 2, false, true));
        fighters.put("Walls", new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed + 3, true, true));
        try (TestServer server = on.in("server-modern-wall")) {
            server.start(ModernServer.NO_SETBACKS);
            ModernStates names = on.states(server, "modern-wall-states");
            try (LagProxy near = new LagProxy(server.joinPort(), new LagProxy.Profile("near", 25, 10, 0.0D), seed);
                 LagProxy far = new LagProxy(server.joinPort(), new LagProxy.Profile("far", 90, 30, 0.5D), seed + 1)) {
                fight(server, names, dir.resolve("modern-wall-blocks.txt").toAbsolutePath(), fighters,
                        new LagProxy[] {near, far, near, far}, problems);
            }
            for (Map.Entry<String, ModernFighter> e : fighters.entrySet()) {
                Files.write(dir.resolve("modern-wall-" + e.getKey() + ".txt"), e.getValue().log(), StandardCharsets.UTF_8);
            }
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() || l.contains("LIVEBLOCKS java")) {
                    problems.add("server log: " + l.trim());
                }
            }
            flags(Violations.read(server.dataFolder().resolve("violations.log")), fighters, problems, report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-wall-report" + on.suffix() + ".md"),
                report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void fight(TestServer server, ModernStates states, Path said, Map<String, ModernFighter> fighters,
                              LagProxy[] links, List<String> problems) throws Exception {
        Random random = new Random(1L);
        int[] from = LiveModernPhaseTest.FROM;
        int changed = from[2] + LiveModernPhaseTest.LENGTH - LiveModernPhaseTest.CHANGED;
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, ModernFighter> e : fighters.entrySet()) {
            e.getValue().region(states, from[0], from[1], changed, LiveModernPhaseTest.WIDTH, LiveModernPhaseTest.HEIGHT,
                    LiveModernPhaseTest.CHANGED);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            clients.add(new ModernClient("127.0.0.1", links[clients.size()].port, e.getKey(), e.getValue()));
        }
        server.awaitJoined(clients);
        server.command("gamerule block_drops false");
        server.command("tp @a " + from[0] + " " + (from[1] + 20) + " " + from[2]);
        Thread.sleep(2000L);
        LiveModernPhaseTest.arena(server);
        LiveModernPhaseTest.ready(server, clients, LiveModernPhaseTest.DIG_SPEED);
        for (ModernClient c : clients) {
            LiveModernPhaseTest.items(server, c);
        }
        server.command("liveblocks start " + said + " " + from[0] + " " + from[1] + " " + changed + " "
                + LiveModernPhaseTest.WIDTH + " " + LiveModernPhaseTest.HEIGHT + " " + LiveModernPhaseTest.CHANGED + " "
                + LiveModernPhaseTest.CANCELLED_PERCENT + " 7 " + String.join(" ", fighters.keySet()));
        server.waitFor(Pattern.compile("LIVEBLOCKS started"), 10);
        ModernFighter walls = fighters.get("Walls");
        for (long s = 0; s < SECONDS || s < 3 * SECONDS && walls.cubes() < BEHIND; s += 10) {
            for (ModernFighter f : fighters.values()) {
                f.on(false);
            }
            for (int i = 0; i < clients.size(); i += 2) {
                // Above the blocks, each pair together: mostly where the blocks change.
                double x = from[0] + random.nextInt(LiveModernPhaseTest.WIDTH - 2) + 0.5D;
                int z = random.nextInt(3) > 0 ? changed + random.nextInt(LiveModernPhaseTest.CHANGED)
                        : from[2] + random.nextInt(LiveModernPhaseTest.LENGTH);
                for (int k = 0; k < 2; k++) {
                    ModernClient c = clients.get(i + k);
                    server.command("tp " + c.name + " " + (x + 2 * k) + " " + (from[1] + LiveModernPhaseTest.WALL) + " "
                            + (z + 0.5D));
                    LiveModernPhaseTest.items(server, c);
                    c.fight(clients.get(i + 1 - k).name);
                }
            }
            // Still at first: a client puts a player who came from far away there at once, and where it shows one is known
            // again when its updates pause (TrackedPlayer.degraded).
            Thread.sleep(1_000L);
            // Between the cheat and its target: how often the changing blocks come between them is chance.
            for (int up = 0; up < 2; up++) {
                server.command("execute at LegitHit facing entity Walls feet rotated ~ 0 run setblock ^ ^" + up
                        + " ^1 stone");
            }
            Thread.sleep(500L);
            for (ModernFighter f : fighters.values()) {
                f.on(true);
            }
            Thread.sleep(8_500L);
        }
        for (int i = 0; i < clients.size(); i++) {
            clients.get(i).fight(null);
        }
        for (ModernFighter f : fighters.values()) {
            f.on(false);
        }
        int line = server.lines();
        server.command("liveblocks stop");
        server.waitFor(Pattern.compile("LIVEBLOCKS stopped"), 10, line);
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
    }

    private static void flags(Violations v, Map<String, ModernFighter> fighters, List<String> problems,
                              StringBuilder report) {
        for (Map.Entry<String, ModernFighter> e : fighters.entrySet()) {
            ModernFighter f = e.getValue();
            Map<String, Integer> seen = v.byCheck(e.getKey());
            boolean cheats = e.getKey().equals("Walls");
            report.append("- ").append(e.getKey()).append(": ").append(f.open()).append(" slag med fri bane, ")
                    .append(f.behind()).append(cheats ? " gennem blokke" : " klik på en spiller bag en blok (ikke slået)")
                    .append(" (").append(f.cubes()).append(" bag en hel blok)")
                    .append(", ").append(f.places()).append(" placeringer, ").append(f.digs()).append(" gravet: ")
                    .append(seen).append('\n');
            if (f.open() < SECONDS / 2) {
                problems.add(e.getKey() + " hardly fought: " + f.open() + " hits");
            }
            int walls = seen.entrySet().stream().filter(c -> c.getKey().startsWith("Wall"))
                    .mapToInt(Map.Entry::getValue).sum();
            boolean confirmed = v.of(e.getKey()).stream()
                    .anyMatch(c -> c.check.startsWith("Wall") && c.line.contains("confirmed=true"));
            if (cheats && (f.behind() < BEHIND || walls < f.cubes() * CAUGHT || !confirmed)) {
                problems.add(e.getKey() + " hit " + f.behind() + " times through blocks, flagged " + walls);
            }
            for (Violations.Entry flag : v.of(e.getKey())) {
                boolean wall = flag.check.startsWith("Wall");
                // One failure of another check says nothing of a player; no wall was between a legit one and its hits.
                if (wall ? !cheats : flag.line.contains("confirmed=true")
                        && !LiveModernPhaseTest.UNLIKE_A_PLAYER.contains(flag.check)) {
                    problems.add((cheats ? "flagged for something else: " : "legit client flagged: ") + flag.line);
                }
            }
        }
    }
}
