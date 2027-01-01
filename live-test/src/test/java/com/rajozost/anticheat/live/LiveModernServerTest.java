package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The same jar on a modern server (Paper 1.21.11, Java 21) with the experimental engine turned on
 * ({@code docs/design/multi-server-version.md}, phase 2): it enables without an error, two 1.21.11 clients join and
 * walk near each other through teleports, a second configuration phase and the server's {@code /tick rate} and
 * {@code freeze}, each session gets exactly the pings and teleports its client answered, and nobody of them is flagged;
 * a client joining while the server ticks slowly neither. The clients that cheat are each flagged by their own check
 * and no other. A trace of one client has its clicks as it made them, and its replay judges its hits as the server did.
 * Without the flag the same server is refused. {@code -Dlive.scenario=modern -Dlive.modernJava=<Java 21>}; report
 * {@code live-test/build/live/live-modern-report.md}.
 */
class LiveModernServerTest {

    private static final int SECONDS = 15;
    /** How long the clients fight before the attributes change. */
    private static final long FIGHT_SECONDS = Long.getLong("live.seconds", 15L);
    /** Each cheat with the check that must flag it, and those that may as well. */
    private static final Map<ModernClient.Cheat, List<String>> CHEATS = new LinkedHashMap<>();

    static {
        CHEATS.put(ModernClient.Cheat.TIMER_FAST, Arrays.asList("TimerA"));
        CHEATS.put(ModernClient.Cheat.TIMER_SLOW, Arrays.asList("TimerB"));
        CHEATS.put(ModernClient.Cheat.DROPS_PINGS, Arrays.asList("BadPacketsA"));
        CHEATS.put(ModernClient.Cheat.IGNORES_TP, Arrays.asList("BadPacketsM"));
        CHEATS.put(ModernClient.Cheat.REACH, Arrays.asList("ReachA", "ReachB"));
        // A ray past the side of the box meets the grown box closer than the real one (ReachB, or MisplaceB when its own
        // aim misses the box); one that meets both can enter the real one just beyond 3 blocks (ReachA).
        // Its clicks hit whether the crosshair is on the player or beside it (KillAuraI).
        CHEATS.put(ModernClient.Cheat.HITBOX, Arrays.asList("HitboxA", "HitboxB", "ReachA", "ReachB",
                "MisplaceB", "KillAuraI"));
        CHEATS.put(ModernClient.Cheat.NO_SWING, Arrays.asList("KillAuraA"));
        // All but one of its targets are off its crosshair, some at the edge of its reach; three hits a click are more
        // clicks than a hand makes, and several in one tick: the shortest gap of every block is 0 (AutoClickerH).
        CHEATS.put(ModernClient.Cheat.MULTI, Arrays.asList("KillAuraI", "KillAuraM", "HitboxA", "HitboxB",
                "ReachA", "ReachB", "AutoClickerA", "AutoClickerC", "AutoClickerH", "AutoClickerJ"));
        // On its target in a single tick: its turns are fastest in the first one, a hand's build up (AimH). And back in
        // the next: a flick for every hit, both turns one jump (KnockbackDisplaceD), always at the middle of its target (AimQ).
        CHEATS.put(ModernClient.Cheat.SNAP, Arrays.asList("KillAuraG", "KillAuraI", "AimH", "AimP", "AimQ",
                "KnockbackDisplaceD"));
        CHEATS.put(ModernClient.Cheat.CLICKER, Arrays.asList("AutoClickerD", "AutoClickerE", "AutoClickerI"));
        CHEATS.put(ModernClient.Cheat.PLACER, Arrays.asList("InteractF"));
    }

    /** They run circles through each other, and every cheat here hits its target whoever stands in front of it. */
    private static final List<String> THROUGH_OTHERS = Arrays.asList("WallB", "WallE");

    private static final String SESSION = " closed: client protocol (\\d+), (\\d+) of (\\d+) pings answered, median"
            + " (\\d+) us, (\\d+) anomalies, (\\d+) teleports and rotations answered, (\\d+) not, (\\d+) unknown, (\\d+) hits judged";
    /**
     * A single failure is a problem for a legit client too, except these two: a runner that stops the clients' process
     * for 200 ms or more can let a client hit before it has read what came meanwhile, as a held view would; and 150 clicks of
     * {@link ModernHand} have no pause and no double click in 0.3 % of its fights.
     */
    private static final List<String> CHANCE = Arrays.asList("BacktrackE count=1 confirmed=false",
            "AutoClickerH count=1 confirmed=false");

    /** {@code failure} holds a check's id, count and confirmation as {@code violations.log} has them. */
    static boolean byChance(String failure) {
        return CHANCE.stream().anyMatch(failure::contains);
    }

    private static final Pattern REFUSED = Pattern.compile("impossible hits cancelled (\\d+).*"
            + "hits passed (\\d+), refused reach (\\d+), hitbox (\\d+).*hits cancelled after a confirmed combat check (\\d+)");

    static final Pattern PLUGIN_ERROR = Pattern.compile("at (\\S+/)?com\\.rajozost\\.|\\[Cryon\\].*(Exception|Error|Cannot )"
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

        try (TestServer server = ModernServer.V1_21_11.plain(dir.resolve("server-modern-off"), cache, java, plugin)) {
            server.start(null);
            boolean refused = server.output(0).stream().anyMatch(l -> l.contains("runs only on a 1.8.8 server"));
            report.append("- Uden flaget afvist: ").append(refused ? "ja" : "NEJ").append('\n');
            if (!refused) {
                problems.add("without the flag the plugin was not refused");
            }
            joinRefused(server, problems, report);
        }
        try (TestServer server = ModernServer.V1_21_11.plain(dir.resolve("server-modern"), cache, java, plugin)
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=-60")) {
            if (helper != null) {
                server.helper(Paths.get(helper));
            }
            // They run as no client does (flags below): set back, they would never meet.
            server.start(ModernServer.NO_SETBACKS);
            run(server, problems, report);
            server.close();
            trace(server, problems, report);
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
        // These run 0.2 a tick in circles, whatever the keys: LiveModernMoveTest has those that move as a client does.
        v.entries.removeIf(e -> e.check.equals("PredictionA")
                || byChance(e.check + e.line.substring(e.line.indexOf(" count="))));
        for (Map.Entry<ModernClient.Cheat, List<String>> e : CHEATS.entrySet()) {
            Map<String, Integer> seen = v.byCheck(e.getKey().name());
            report.append("- ").append(e.getKey()).append(": ").append(seen).append('\n');
            String must = e.getValue().get(0);
            Set<String> named = new HashSet<>(seen.keySet());
            named.removeAll(THROUGH_OTHERS);
            if (!named.contains(must) || !e.getValue().containsAll(named)) {
                problems.add(e.getKey() + " should be flagged by " + must + ", and at most by " + e.getValue() + ": " + seen);
            }
        }
        for (Violations.Entry e : v.entries) {
            if (e.player.startsWith("Modern")) {
                problems.add("legit client flagged: " + e.line);
            }
        }
    }

    /** Who fights, whom, and round which spot: the legit clients and two cheats, and the auras a hundred blocks away. */
    private static final String[][] FIGHTS = {
            {"Modern1", "Modern2", "-150.5 -60 -150.5"}, {"Modern2", "Modern1", "-148.5 -60 -150.5"},
            {"REACH", "Modern1", "-150.5 -60 -146"}, {"HITBOX", "Modern2", "-148.5 -60 -153"},
            {"NO_SWING", "CLICKER", "-250.5 -60 -150.5"}, {"CLICKER", "NO_SWING", "-248.5 -60 -150.5"},
            {"SNAP", "NO_SWING", "-250.5 -60 -148.5"}, {"MULTI", "CLICKER", "-249.5 -60 -152"}};

    /**
     * The clients run circles into each other, sneak and hit, while the server turns the legit ones; then one of those
     * reaches farther and the other is taller, as the server's attributes say.
     */
    private static void fight(TestServer server, List<ModernClient> clients, List<ModernClient> cheats)
            throws Exception {
        List<ModernClient> all = new ArrayList<>(clients);
        all.addAll(cheats);
        for (String[] f : FIGHTS) {
            server.command("effect give " + f[0] + " minecraft:resistance infinite 255 true");
            server.command("tp " + f[0] + " " + f[2]);
        }
        Thread.sleep(1000L);
        for (ModernClient c : all) {
            for (String[] f : FIGHTS) {
                if (f[0].equals(c.name)) {
                    c.fight(f[1]);
                }
            }
        }
        // Rotations alone (ClientboundPlayerRotationPacket): absolute, relative, and to look at a point (no answer).
        for (String turn : new String[]{"rotate Modern1 90 10", "rotate Modern1 ~30 ~-5", "rotate Modern2 180 0",
                "rotate Modern2 facing entity Modern1 eyes", "rotate Modern1 45 80"}) {
            Thread.sleep(FIGHT_SECONDS * 1000L / 6);
            server.command(turn);
        }
        Thread.sleep(FIGHT_SECONDS * 1000L / 6);
        server.command("attribute Modern1 minecraft:entity_interaction_range base set 4.5");
        server.command("attribute Modern2 minecraft:scale base set 1.6");
        server.command("tp Modern1 -152.5 -60 -150.5");
        Thread.sleep(SECONDS * 1000L);
        server.command("tp Modern1 " + FIGHTS[0][2]);
        server.command("attribute Modern1 minecraft:entity_interaction_range base set 3");
        server.command("attribute Modern2 minecraft:scale base set 1");
        Thread.sleep(SECONDS * 300L);
        for (ModernClient c : all) {
            c.fight(null);
        }
        if (clients.get(0).farHits() == 0) {
            throw new AssertionError("Modern1 never used its longer reach");
        }
    }

    /** Modern1 places, uses, digs and clicks; its trace goes on through {@link #fight}. */
    private static void work(TestServer server, ModernClient client) throws Exception {
        for (String item : new String[]{"hotbar.0 with obsidian 8", "hotbar.1 with diamond_sword", "hotbar.2 with bow",
                "hotbar.3 with spectral_arrow 8", "weapon.offhand with end_crystal 8"}) {
            server.command("item replace entity " + client.name + " " + item);
        }
        Thread.sleep(500L);
        client.startWork();
        for (int i = 0; client.working() && i < 200; i++) {
            Thread.sleep(100L);
        }
        Thread.sleep(500L);
        server.command("kill @e[type=minecraft:end_crystal]");
    }

    /** The clicks of {@link ModernClient#startWork} as the trace has them, and the fight as its replay judges it. */
    private static final List<String> CLICKS = Arrays.asList(
            "item 49", "click 1", "at -193 -61 -197, 8 16 8",
            "item 276", "slot 1",
            "item 276", "click 1", "at -193 -60 -197, 8 16 8", "item 276", "does 0", "click 255",
            "off hand 2: 426 0 -193 -60 -197 1", "off hand 0: -1 0 0 0 0 0",
            "off hand 4: 276 0 0 0 0 0", "off hand 4: 426 0 0 0 0 0",
            "dig 0", "digs -193 -60 -197 with 276", "dig 1",
            "item 261", "slot 2", "item 261", "does 2", "click 255", "dig 5",
            "window 0 37 0 0", "closed 0");

    private static void trace(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        List<Path> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> all = Files.list(server.dataFolder().resolve("traces"))) {
            all.filter(f -> f.toString().endsWith(".actrace")).forEach(files::add);
        }
        if (files.size() != 2) {
            problems.add("two traces expected: " + files);
        }
        for (Path file : files) {
            ModernTrace trace = new ModernTrace(file);
            report.append("- Trace ").append(file.getFileName()).append(": ").append(trace.clicks.size())
                    .append(" klik-hændelser, crystals ").append(trace.crystals).append(" (").append(trace.crystalsGone)
                    .append(" fjernet), ").append(trace.judged).append(" af ").append(trace.attacks)
                    .append(" slag bedømt i afspilningen, fejl ").append(trace.flags).append('\n');
            if (trace.attacks < 25 || trace.judged < trace.attacks * 0.9 || !trace.flags.isEmpty()) {
                problems.add(file.getFileName() + ": the replay judges " + trace.judged + " of " + trace.attacks
                        + " hits, fails " + trace.flags);
            }
            if (!file.getFileName().toString().contains("Modern1")) {
                continue;
            }
            if (!trace.clicks.equals(CLICKS)) {
                problems.add("the trace's clicks are " + trace.clicks + ", not " + CLICKS);
            }
            if (!trace.crystals.equals(Collections.singletonList("-192.5 -59.0 -196.5")) || trace.crystalsGone != 1) {
                problems.add("the trace's crystals: " + trace.crystals + ", removed " + trace.crystalsGone);
            }
        }
    }

    /** A server the plugin refuses is left as it was: players join it and play. */
    private static void joinRefused(TestServer server, List<String> problems, StringBuilder report)
            throws InterruptedException {
        String played;
        try {
            ModernClient client = new ModernClient("127.0.0.1", server.joinPort(), "Modern0");
            Thread.sleep(SECONDS * 200L);
            played = client.closed() != null ? client.closed() : client.ticks() == 0 ? "no tick" : null;
            client.disconnect();
        } catch (IOException e) {
            played = e.toString();
        }
        report.append("- En spiller joiner den afviste server: ").append(played == null ? "ja" : "NEJ").append('\n');
        if (played != null) {
            problems.add("nobody can join the server that refused the plugin: " + played);
        }
    }

    /** Impossible hits never reach the server, nor do those after a confirmed one; a legit client's all do. */
    private static void refusedHits(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        for (String name : new String[]{"REACH", "HITBOX", "MULTI", "Modern1", "Modern2"}) {
            int from = server.lines();
            server.command("cryon info " + name);
            Thread.sleep(300L);
            Matcher m = REFUSED.matcher(String.join(" ", server.output(from)));
            if (!m.find()) {
                problems.add("/cryon info " + name + " does not say which hits were refused");
                continue;
            }
            int judged = Integer.parseInt(m.group(3)) + Integer.parseInt(m.group(4));
            int refused = Integer.parseInt(m.group(1)) + judged;
            int after = Integer.parseInt(m.group(5));
            report.append("- ").append(name).append(": ").append(m.group(2)).append(" slag nåede serveren, ").append(refused)
                    .append(" umulige gjorde ikke (").append(judged).append(" af dem dømt med tickets rotation), og ")
                    .append(after).append(" efter et bekræftet flag\n");
            boolean legit = name.startsWith("Modern");
            if (legit ? refused + after > 0 || m.group(2).equals("0") : refused == 0 || after == 0) {
                problems.add(name + ": " + refused + " hits refused, " + after + " after a confirmed flag, "
                        + m.group(2) + " passed");
            }
            // Beside the player only the rotation of the tick shows that it misses; a hit from too far away is mostly
            // impossible in any direction, and refused as it arrives.
            if (name.equals("HITBOX") && judged == 0) {
                problems.add("no hit of HITBOX was refused with the rotation of its tick");
            }
        }
    }

    private static void run(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        List<ModernClient> clients = new ArrayList<>();
        clients.add(new ModernClient("127.0.0.1", server.joinPort(), "Modern1"));
        clients.add(new ModernClient("127.0.0.1", server.joinPort(), "Modern2"));
        List<ModernClient> cheats = new ArrayList<>();
        for (ModernClient.Cheat cheat : CHEATS.keySet()) {
            cheats.add(new ModernClient("127.0.0.1", server.joinPort(), cheat.name()));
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
        server.command("cryon trace Modern1");
        server.command("cryon trace Modern2");
        work(server, clients.get(0));
        fight(server, clients, cheats);
        server.command("cryon trace Modern1");
        server.command("cryon trace Modern2");
        refusedHits(server, problems, report);
        for (ModernClient c : cheats) {
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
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
        ModernClient late = new ModernClient("127.0.0.1", server.joinPort(), "Modern3");
        Thread.sleep(SECONDS * 500L);
        if (late.closed() != null || late.ticks() == 0) {
            problems.add("Modern3 did not play: " + late.closed());
        }
        late.disconnect();
        server.command("tick rate 20");
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
                continue;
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
                    .append(" besvaret (klienten: ").append(c.teleports()).append(" + ").append(c.rotations())
                    .append(" rotationer), ").append(sum[6])
                    .append(" ikke, ").append(sum[7]).append(" ukendte; slag: ").append(sum[8]).append(" bedømt (klienten: ").append(c.hits())
                    .append(", ").append(c.farHits()).append(" fra over 3 blokke)\n");
            // A hit on a player whose last updates are not answered yet may go unjudged, hardly more.
            if (c.hits() < 25 || sum[8] < c.hits() * 0.9 || sum[8] > c.hits()) {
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
            if (sum[5] != c.teleports() + c.rotations() || c.rotations() == 0 || sum[6] != 0 || sum[7] != 0) {
                problems.add(c.name + ": the client answered " + c.teleports() + " teleports and " + c.rotations()
                        + " rotations, its sessions saw " + sum[5] + " answered, " + sum[6] + " not and " + sum[7]
                        + " unknown");
            }
        }
    }
}
