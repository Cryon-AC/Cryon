package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Connection;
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
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/** Pairs of players, or larger groups, that fight in pens of their own on a real modern server, each on a line of its own. */
final class ModernDuels {

    /** The longest side of a group's pen, inside its walls. */
    private static final int SIZE = 13;

    /** What a test is called, on which server, and what it may ask of its players. */
    static final class Plan {
        /** Of its files: {@code live-modern-<name>-report.md}. */
        String name;
        String title;
        /** What {@code config.yml} says beside the defaults, or null. */
        String config;
        /** What the players hold. */
        String item;
        long seconds;
        /** Whether who cheats had its chances: they fight on until then, for as long again at the most. */
        BooleanSupplier enough = () -> true;
        /** Hits that make a fight. */
        int hits;
        /** Players in a pen, each fighting the one after it. */
        int group = 2;
        /** Cows in each pen; with some the players fight those. */
        int cows;
        /** Blocks from side to side of a pen: 1 for a lane where nobody gets past another. */
        int wide = SIZE;
        /** The start of the names of the rules that may not flag a legit player: "" for all. */
        List<String> judged = Arrays.asList("");
    }

    /** One of a group. */
    static final class Player {
        final ModernBuilder fighter;
        final IntSupplier hits;
        final LineModule module;
        /** Null: nothing stands between it and the server, so the kernel's TCP data is about its own machine. */
        final LagProxy.Profile line;
        /** One of these must flag it; none: it is legit. */
        final List<String> flags;
        private ModernClient client;

        Player(ModernBuilder fighter, IntSupplier hits, LineModule module, LagProxy.Profile line, String... flags) {
            this.fighter = fighter;
            this.hits = hits;
            this.module = module;
            this.line = line;
            this.flags = Arrays.asList(flags);
        }
    }

    private final Plan plan;
    private final List<String> problems = new ArrayList<>();
    private final List<LagProxy> lines = new ArrayList<>();
    private final Map<String, Player> players = new LinkedHashMap<>();
    private final List<ModernClient> clients = new ArrayList<>();

    private TestServer server;

    ModernDuels(Plan plan) {
        this.plan = plan;
    }

    void add(String name, Player player) {
        players.put(name, player);
    }

    /** Lets them fight: who cheats must be flagged, and nobody else. */
    void run() throws Exception {
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## " + plan.title + " (" + on + ")\n\n");
        try (TestServer started = on.in("server-modern-" + plan.name)) {
            server = started;
            if (plan.cows > 0) {
                server.mobs();
            }
            server.start(plan.config);
            server.command("gamerule spawn_mobs false");
            try {
                join(on.states(server, "modern-" + plan.name + "-states"));
                ServerStops stops = ServerStops.start(server, 0L, ServerStops.Kind.NONE);
                fight();
                report.append(stops.end());
                leave(report);
            } finally {
                for (LagProxy line : lines) {
                    line.close();
                }
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            players.forEach((name, p) -> judge(v, name, p, report));
        }
        for (Map.Entry<String, Player> e : players.entrySet()) {
            if (e.getValue().fighter instanceof ModernRunner) {
                Files.write(Paths.get(System.getProperty("live.dir"), "modern-" + plan.name + "-" + e.getKey() + ".txt"),
                        ((ModernRunner) e.getValue().fighter).ticks(), StandardCharsets.UTF_8);
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-" + plan.name + "-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void join(ModernStates states) throws Exception {
        for (Map.Entry<String, Player> e : players.entrySet()) {
            Player p = e.getValue();
            int port = server.joinPort();
            if (p.line != null) {
                lines.add(new LagProxy(port, p.line, lines.size() + 1L));
                port = lines.get(lines.size() - 1).port;
            }
            int[] pen = pen(clients.size());
            p.fighter.region(states, pen[0], pen[1], pen[2], SIZE, LiveModernPhaseTest.HEIGHT, SIZE);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            p.client = new ModernClient("127.0.0.1", port, e.getKey(), p.fighter);
            if (p.module != null) {
                p.client.line(p.module);
            }
            clients.add(p.client);
        }
        server.awaitJoined(clients);
        LiveModernPhaseTest.ready(server, clients, LiveModernPhaseTest.DIG_SPEED);
        server.command("gamerule block_drops false");
        for (int i = 0; i < clients.size(); i++) {
            int[] pen = pen(i);
            if (i % plan.group == 0) {
                walls(pen);
            }
            server.command("tp " + clients.get(i).name + " " + (pen[0] + 4 + 4 * (i % plan.group) + 0.5D) + " " + pen[1] + " "
                    + (pen[2] + plan.wide / 2.0D));
            LiveModernPhaseTest.items(server, clients.get(i), plan.item);
        }
        Thread.sleep(3000L);
    }

    private void walls(int[] pen) throws Exception {
        int[] far = {pen[0] + SIZE, pen[1] + LiveModernPhaseTest.WALL, pen[2] + plan.wide};
        server.command("forceload add " + pen[0] + " " + pen[2] + " " + far[0] + " " + far[2]);
        Thread.sleep(500L);
        server.command("fill " + (pen[0] - 1) + " " + (pen[1] - 1) + " " + (pen[2] - 1) + " " + far[0] + " " + far[1] + " "
                + far[2] + " stone outline");
        for (int i = 0; i < plan.cows; i++) {
            server.command("summon minecraft:cow " + (pen[0] + 2 + 4 * i) + " " + pen[1] + " " + (pen[2] + 3)
                    + " {PersistenceRequired:1b,Invulnerable:1b}");
        }
    }

    private int[] pen(int player) {
        int[] from = LiveModernPhaseTest.FROM;
        return new int[] {from[0] + 64 * (player / plan.group), from[1], from[2]};
    }

    /** Fights and rests by turns: a line shows what it is while nobody fights. */
    private void fight() throws Exception {
        for (long s = 0; s < plan.seconds || s < 2 * plan.seconds && !plan.enough.getAsBoolean(); s += 30) {
            on(true);
            Thread.sleep(20_000L);
            on(false);
            Thread.sleep(10_000L);
        }
    }

    private void leave(StringBuilder report) throws Exception {
        if (Connection.BOTS >= Protocols.V1_21_2) {
            // They say when their ticks end: their hits are held until then and judged on the server.
            List<String> legit = new ArrayList<>();
            int sent = 0;
            for (Map.Entry<String, Player> e : players.entrySet()) {
                Player p = e.getValue();
                if (p.flags.isEmpty() && p.client.closed() == null) {
                    legit.add(e.getKey());
                    sent += p.hits.getAsInt();
                }
            }
            problems.addAll(HeldHits.problems(server, legit, sent * 9 / 10, report));
        }
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
        for (String l : server.output(0)) {
            if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                problems.add("server log: " + l.trim());
            }
        }
    }

    private void on(boolean fight) {
        int i = 0;
        for (Player p : players.values()) {
            p.client.fight(!fight ? null : plan.cows > 0 ? ModernClient.COWS
                    : clients.get(i - i % plan.group + (i + 1) % plan.group).name);
            p.fighter.on(fight);
            if (p.module != null) {
                p.module.on(fight || p.flags.isEmpty());
            }
            i++;
        }
    }

    private void judge(Violations v, String name, Player p, StringBuilder report) {
        report.append("- ").append(name).append(p.line == null ? "" : " (" + p.line + ")").append(": ")
                .append(p.hits.getAsInt()).append(" slag");
        if (p.module != null) {
            report.append(", holdt igen ").append(p.module.holds()).append(" gange");
        }
        report.append(": ").append(v.byCheck(name)).append('\n');
        if (p.hits.getAsInt() < plan.hits) {
            problems.add(name + " hardly fought: " + p.hits.getAsInt() + " hits");
        }
        boolean caught = false;
        for (Violations.Entry flag : v.of(name)) {
            // One failure says nothing of a player.
            boolean confirmed = flag.line.contains("confirmed=true");
            caught |= confirmed && p.flags.stream().anyMatch(flag.check::startsWith);
            if (confirmed && p.flags.isEmpty() && plan.judged.stream().anyMatch(flag.check::startsWith)) {
                problems.add("legit client flagged: " + flag.line);
            }
        }
        if (!p.flags.isEmpty() && !caught) {
            problems.add(name + " should be flagged by one of " + p.flags + ": " + v.byCheck(name));
        }
    }
}
