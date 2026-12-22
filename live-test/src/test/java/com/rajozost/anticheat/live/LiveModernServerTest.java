package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The same jar on a modern server (Paper 1.21.11, Java 21) with the experimental engine turned on
 * ({@code docs/design/multi-server-version.md}, phase 2): it enables without an error, two 1.21.11 clients join and
 * walk near each other through teleports, a second configuration phase and the server's {@code /tick rate} and
 * {@code freeze}, each session gets exactly the pings and teleports its client answered, and nobody of them is flagged;
 * a client joining while the server ticks slowly neither. Four clients that cheat are each flagged by their own check
 * and no other. Without the flag the same server is refused. {@code -Dlive.scenario=modern -Dlive.modernJava=<Java 21>}; report
 * {@code live-test/build/live/live-modern-report.md}.
 */
class LiveModernServerTest {

    private static final int SECONDS = 15;
    /** Each cheat with the checks that may flag it; at least one must. */
    private static final Map<ModernClient.Cheat, List<String>> CHEATS = new LinkedHashMap<>();

    static {
        CHEATS.put(ModernClient.Cheat.TIMER_FAST, Arrays.asList("TimerA", "TimerC"));
        CHEATS.put(ModernClient.Cheat.TIMER_SLOW, Arrays.asList("TimerB"));
        CHEATS.put(ModernClient.Cheat.DROPS_PINGS, Arrays.asList("BadPacketsA"));
        CHEATS.put(ModernClient.Cheat.IGNORES_TP, Arrays.asList("BadPacketsM"));
        CHEATS.put(ModernClient.Cheat.REACH, Arrays.asList("ReachA", "ReachB"));
        CHEATS.put(ModernClient.Cheat.HITBOX, Arrays.asList("HitboxA"));
    }

    private static final String SESSION = " closed: client protocol (\\d+), (\\d+) of (\\d+) pings answered, median"
            + " (\\d+) us, (\\d+) anomalies, (\\d+) teleports answered, (\\d+) not, (\\d+) unknown, (\\d+) hits judged";
    private static final Pattern PLUGIN_ERROR = Pattern.compile("at com\\.rajozost\\.|\\[Cryon\\].*(Exception|Error)"
            + "|(ERROR|SEVERE)\\]: \\[Cryon\\]|Could not pass event .* to Cryon|packetevents.*(Exception|ERROR)");

    @Test
    void modernServer() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        String helper = System.getProperty("live.helper");
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Moderne server (Paper 1.21.11, eksperimentel motor)\n\n");

        try (TestServer server = TestServer.modern(dir.resolve("server-modern-off"), cache, java, plugin)) {
            server.start(null);
            boolean refused = server.output(0).stream().anyMatch(l -> l.contains("runs only on a 1.8.8 server"));
            report.append("- Uden flaget afvist: ").append(refused ? "ja" : "NEJ").append('\n');
            if (!refused) {
                problems.add("without the flag the plugin was not refused");
            }
        }
        try (TestServer server = TestServer.modern(dir.resolve("server-modern"), cache, java, plugin)
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=-60")) {
            if (helper != null) {
                server.helper(Paths.get(helper));
            }
            server.start(null);
            run(server, problems, report);
            server.close();
            flags(Violations.read(server.dataFolder().resolve("violations.log")), problems, report);
            for (String l : server.output(0)) {
                if (PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void flags(Violations v, List<String> problems, StringBuilder report) {
        for (Map.Entry<ModernClient.Cheat, List<String>> e : CHEATS.entrySet()) {
            Map<String, Integer> seen = v.byCheck(e.getKey().name());
            report.append("- ").append(e.getKey()).append(": ").append(seen).append('\n');
            if (Collections.disjoint(seen.keySet(), e.getValue()) || !e.getValue().containsAll(seen.keySet())) {
                problems.add(e.getKey() + " should be flagged by " + e.getValue() + " only: " + seen);
            }
        }
        for (Violations.Entry e : v.entries) {
            if (e.player.startsWith("Modern")) {
                problems.add("legit client flagged: " + e.line);
            }
        }
    }

    /**
     * The two legit clients and the two that cheat at hitting run circles into each other, sneak and hit; then one of the
     * legit ones reaches farther and the other is taller, as the server's attributes say.
     */
    private static void fight(TestServer server, List<ModernClient> clients, List<ModernClient> cheats,
                              StringBuilder report) throws Exception {
        List<ModernClient> fighters = new ArrayList<>(clients);
        for (ModernClient c : cheats) {
            if (c.name.equals("REACH") || c.name.equals("HITBOX")) {
                fighters.add(c);
            }
        }
        String[] places = {"-150.5 -60 -150.5", "-148.5 -60 -150.5", "-150.5 -60 -146", "-148.5 -60 -153"};
        for (int i = 0; i < fighters.size(); i++) {
            server.command("effect give " + fighters.get(i).name + " minecraft:resistance infinite 255 true");
            server.command("tp " + fighters.get(i).name + " " + places[i]);
        }
        Thread.sleep(1000L);
        for (ModernClient c : fighters) {
            c.fight(true);
        }
        Thread.sleep(SECONDS * 1000L);
        server.command("attribute Modern1 minecraft:entity_interaction_range base set 4.5");
        server.command("attribute Modern2 minecraft:scale base set 1.6");
        server.command("tp Modern1 -152.5 -60 -150.5");
        Thread.sleep(SECONDS * 1000L);
        server.command("tp Modern1 " + places[0]);
        server.command("attribute Modern1 minecraft:entity_interaction_range base set 3");
        server.command("attribute Modern2 minecraft:scale base set 1");
        Thread.sleep(SECONDS * 300L);
        for (ModernClient c : fighters) {
            c.fight(false);
        }
        if (clients.get(0).farHits() == 0) {
            throw new AssertionError("Modern1 never used its longer reach");
        }
    }

    private static void run(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        List<ModernClient> clients = new ArrayList<>();
        clients.add(new ModernClient("127.0.0.1", server.port, "Modern1"));
        clients.add(new ModernClient("127.0.0.1", server.port, "Modern2"));
        List<ModernClient> cheats = new ArrayList<>();
        for (ModernClient.Cheat cheat : CHEATS.keySet()) {
            cheats.add(new ModernClient("127.0.0.1", server.port, cheat.name()));
        }
        Thread.sleep(SECONDS * 500L);
        // Teleports in play: absolute, and relative (the answer is then wherever the client stands).
        server.command("tp Modern1 -195.5 -60 -195.5");
        server.command("execute as Modern2 at @s run tp @s ~3 ~ ~3");
        Thread.sleep(500L);
        for (ModernClient c : cheats) {
            c.cheat(ModernClient.Cheat.valueOf(c.name));
        }
        server.command("execute as IGNORES_TP at @s run tp @s ~3 ~ ~3");
        Thread.sleep(SECONDS * 1000L);
        fight(server, clients, cheats, report);
        for (ModernClient c : cheats) {
            if (c.closed() != null) {
                problems.add(c.name + " lost its connection: " + c.closed());
            }
            c.disconnect();
        }
        // The client's ticks are as long as the server's, but never shorter than 50 ms, and normal while it is frozen.
        for (String tick : new String[]{"rate 10", "rate 40", "rate 7", "freeze", "unfreeze", "rate 20"}) {
            server.command("tick " + tick);
            Thread.sleep(3000L);
        }
        // Back to the configuration phase for two seconds: no ping may reach the client there, and the join after it is
        // a new session.
        server.command("livereconfigure");
        Thread.sleep(SECONDS * 500L);
        server.command("tick rate 10");
        Thread.sleep(1000L);
        ModernClient late = new ModernClient("127.0.0.1", server.port, "Modern3");
        Thread.sleep(SECONDS * 500L);
        if (late.closed() != null || late.ticks() == 0) {
            problems.add("Modern3 did not play: " + late.closed());
        }
        late.disconnect();
        server.command("tick rate 20");
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(c.name + " lost its connection: " + c.closed());
            }
            Pattern closed = Pattern.compile("Session of " + c.name + SESSION);
            int from = server.lines();
            // Its last answers are on the wire: the server reads them before the connection's end.
            c.disconnect();
            server.waitFor(closed, 20, from);
            // Protocol, pings answered and sent, median, anomalies, teleports answered, not answered and unknown.
            int[] sum = new int[9];
            int sessions = 0;
            for (String line : server.output(0)) {
                Matcher m = closed.matcher(line);
                if (m.find()) {
                    sessions++;
                    for (int i = 0; i < sum.length; i++) {
                        sum[i] += Integer.parseInt(m.group(i + 1));
                    }
                }
            }
            report.append("- ").append(c.name).append(": ").append(sessions).append(" sessioner, ").append(c.ticks())
                    .append(" ticks; pings: ").append(sum[2]).append(" sendt, ").append(sum[1])
                    .append(" besvaret (klienten: ").append(c.pings()).append("), median ").append(sum[3] / sessions)
                    .append(" us, anomalier ").append(sum[4]).append("; teleports: ").append(sum[5])
                    .append(" besvaret (klienten: ").append(c.teleports()).append("), ").append(sum[6])
                    .append(" ikke, ").append(sum[7]).append(" ukendte; slag: ").append(sum[8]).append(" bedømt (klienten: ").append(c.hits())
                    .append(", ").append(c.farHits()).append(" fra over 3 blokke)\n");
            // A hit on a player whose last updates are not answered yet may go unjudged, hardly more.
            if (c.hits() < 50 || sum[8] < c.hits() * 0.9 || sum[8] > c.hits()) {
                problems.add(c.name + ": " + sum[8] + " of " + c.hits() + " hits judged");
            }
            // The join, and the join after the second configuration phase.
            if (sessions != 2 || c.configurations() != 1) {
                problems.add(c.name + ": " + sessions + " sessions, " + c.configurations() + " configuration phases");
            }
            if (sum[0] != 774 * sessions) {
                problems.add(c.name + ": a client protocol other than 774");
            }
            // One ping per tick from the first movement packet on; a slow runner may miss some ticks.
            if (sum[2] < SECONDS * 10) {
                problems.add(c.name + ": only " + sum[2] + " pings in " + SECONDS + " s");
            }
            // The last few can still be on their way when the client leaves.
            if (sum[1] < sum[2] - 5 || sum[1] > c.pings() || sum[1] < c.pings() - 5) {
                problems.add(c.name + ": " + sum[1] + " of " + sum[2] + " pings answered, the client answered "
                        + c.pings());
            }
            if (sum[4] != 0) {
                problems.add(c.name + ": " + sum[4] + " latency anomalies");
            }
            if (sum[5] != c.teleports() || sum[6] != 0 || sum[7] != 0) {
                problems.add(c.name + ": the client answered " + c.teleports() + " teleports, its sessions saw " + sum[5]
                        + " answered, " + sum[6] + " not and " + sum[7] + " unknown");
            }
        }
    }
}
