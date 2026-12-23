package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Walker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * PacketEvents is shaded into the plugin jar (relocated, its own instance). Two real servers: the plugin alone, and
 * next to the standalone PacketEvents plugin (what another plugin, e.g. an older Grim setup, brings). On each: a reach
 * cheat must be flagged and a legit walker not; every connection carries our handlers exactly once (and the
 * standalone's once, when it is there); then three {@code /reload}s with nobody online must leave no extra handlers
 * and no extra threads (by name, beyond Bukkit's async pool and the JDK's keep-alive timer), and a reach cheat
 * joining afterwards must be flagged again. The first server starts with an old config.yml and has its menu opened
 * ({@link MenuTour}). {@code -Dlive.scenario=packetevents};
 * report {@code live-test/build/live/live-packetevents-report.md}.
 */
class LivePacketEventsTest {

    private static final int GROUND = 4;
    private static final String OURS = "cryon";
    private static final String[] HANDLERS = {"pe-decoder-", "pe-encoder-"};
    /**
     * Threads that come and go on their own and are no leak: Bukkit's async scheduler pool (cached, a worker lives
     * 60 s idle) and the JDK's HTTP keep-alive timer. Every other thread a reload leaves behind is a leak.
     */
    private static final Pattern TRANSIENT = Pattern.compile("Craft Scheduler.*|Keep-Alive-Time.*");

    @Test
    void packetEvents() throws Exception {
        if (!"packetevents".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        String helper = System.getProperty("live.helper");
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## PacketEvents indbygget (shaded)\n\n");
        for (boolean standalone : new boolean[] {false, true}) {
            String name = standalone ? "Med standalone PacketEvents ved siden af" : "Alene";
            report.append("### ").append(name).append("\n\n");
            List<String> found = new ArrayList<>();
            try (TestServer server = new TestServer(dir.resolve(standalone ? "server-pe-standalone" : "server-pe-alone"),
                    cache, java, plugin)) {
                if (helper != null) {
                    server.helper(Paths.get(helper));
                }
                if (standalone) {
                    server.standalonePacketEvents();
                } else {
                    server.oldDataFolder(MenuTour.OLD_CONFIG);
                }
                server.start(null);
                if (!standalone) {
                    // The rename: plugins/AntiCheat189 became plugins/Cryon on the first start.
                    boolean moved = Files.exists(server.dataFolder().resolve(TestServer.OLD_MARKER))
                            && !Files.exists(server.dir.resolve("plugins").resolve("AntiCheat189"));
                    report.append("- plugins/AntiCheat189 flyttet til plugins/Cryon: ").append(moved ? "ja" : "NEJ")
                            .append('\n');
                    if (!moved) {
                        found.add("plugins/AntiCheat189 was not moved to plugins/Cryon");
                    }
                    MenuTour.run(server, found, report);
                }
                run(server, standalone, found, report);
                server.close();
                for (String e : LiveServerTest.pluginErrors(server.output(0))) {
                    found.add("server log: " + e);
                }
            }
            report.append(found.isEmpty() ? "Resultat: OK\n\n" : "Resultat: FEJL\n\n");
            for (String p : found) {
                report.append("- ").append(p).append('\n');
                problems.add(name + ": " + p);
            }
        }
        Files.write(dir.resolve("live-packetevents-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void run(TestServer server, boolean standalone, List<String> problems, StringBuilder report)
            throws Exception {
        Path log = server.dataFolder().resolve("violations.log");
        // ---- play: a reach cheat and a legit walker ----
        List<Bot> bots = play(server, "Reach1", "Dummy1", "Walker1", 0x9E1L);
        pipelines(server, standalone, problems, report, "før reload");
        for (Bot b : bots) {
            b.go = false;
            b.disconnect();
        }
        Thread.sleep(2500);
        // ---- three reloads with nobody online ----
        List<String> namesBefore = names(server);
        long before = namesBefore.size();
        List<String> leaked = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int from = server.lines();
            server.command("reload");
            server.waitFor(Pattern.compile("Reload complete"), 120, from);
            Thread.sleep(3000);
            List<String> now = names(server);
            List<String> extra = added(namesBefore, now);
            report.append(String.format(Locale.ROOT, "- Reload %d: %d tråde (før: %d), nye: %s%n", i + 1, now.size(),
                    before, extra));
            extra.removeIf(n -> TRANSIENT.matcher(n).matches());
            leaked = extra;
        }
        if (!leaked.isEmpty()) {
            problems.add("threads left behind by 3 reloads: " + leaked);
        }
        // violations.log is closed on disable: everything before the reloads is in it now.
        Map<String, Integer> first = Violations.read(log).byCheck("Reach1");
        Map<String, Integer> walker = Violations.read(log).byCheck("Walker1");
        // ---- after the reloads: a new reach cheat must be checked by the new instance ----
        bots = play(server, "Reach2", "Dummy2", "Walker2", 0x9E2L);
        pipelines(server, standalone, problems, report, "efter 3 reloads");
        for (Bot b : bots) {
            b.go = false;
            b.disconnect();
        }
        Thread.sleep(2500);
        server.command("save-all");
        Thread.sleep(1000);
        server.close();
        Violations v = Violations.read(log);
        Map<String, Integer> second = v.byCheck("Reach2");
        Map<String, Integer> walker2 = v.byCheck("Walker2");
        report.append("- Reach-snyd før reload: ").append(first).append(", efter: ").append(second).append('\n');
        report.append("- Legit walker før reload: ").append(walker).append(", efter: ").append(walker2).append("\n\n");
        if (!caught(first)) {
            problems.add("reach cheat not caught before the reloads: " + first);
        }
        if (!caught(second)) {
            problems.add("reach cheat not caught after the reloads: " + second);
        }
        if (!walker.isEmpty() || !walker2.isEmpty()) {
            problems.add("legit walker flagged: " + walker + " / " + walker2);
        }
    }

    private static boolean caught(Map<String, Integer> flags) {
        for (String c : Arrays.asList("ReachA", "ReachB", "HitboxA", "HitboxB")) {
            if (flags.containsKey(c)) {
                return true;
            }
        }
        return false;
    }

    /** Joins the three bots, places them like LiveServerTest's reach arena and lets them play for 15 s. */
    private static List<Bot> play(TestServer server, String reach, String dummy, String walker, long seed)
            throws Exception {
        Bot cheat = new Bot(reach, seed, Cheats.reach(dummy));
        Bot target = new Bot(dummy, seed + 1, new Dummy());
        Bot legit = new Bot(walker, seed + 2, new Walker(0.5, 30.5, 9));
        List<Bot> bots = Arrays.asList(cheat, target, legit);
        double[][] at = {{300.5, 0.5, -90}, {304.5, 0.5, 90}, {0.5, 30.5, 0}};
        for (Bot b : bots) {
            b.fps = 60;
            b.connect("127.0.0.1", server.port);
            Thread.sleep(150);
        }
        long end = System.nanoTime() + 30_000_000_000L;
        while (!bots.stream().allMatch(b -> b.spawned || !b.connected())) {
            if (System.nanoTime() > end) {
                throw new IOException("bots did not spawn: " + server.tail(30));
            }
            Thread.sleep(100);
        }
        for (int i = 0; i < bots.size(); i++) {
            server.command(String.format(Locale.ROOT, "tp %s %.2f %d %.2f %.1f 0", bots.get(i).name, at[i][0], GROUND,
                    at[i][1], at[i][2]));
            server.command("effect " + bots.get(i).name + " 11 100000 255 true");
        }
        Thread.sleep(4000);
        for (Bot b : bots) {
            b.go = true;
        }
        Thread.sleep(15_000);
        return bots;
    }

    /** Every online player's pipeline: our handlers exactly once, the standalone's once when it is installed. */
    private static void pipelines(TestServer server, boolean standalone, List<String> problems, StringBuilder report,
                                  String when) throws Exception {
        int from = server.lines();
        server.command("livepipe");
        int endLine = server.waitFor(Pattern.compile("LIVEPIPE end"), 20, from);
        Pattern line = Pattern.compile("LIVEPIPE (\\S+) (\\S+)");
        int players = 0;
        for (String s : server.output(from).subList(0, endLine - from)) {
            Matcher m = line.matcher(s);
            if (!m.find()) {
                continue;
            }
            players++;
            List<String> names = Arrays.asList(m.group(2).split(","));
            for (String h : HANDLERS) {
                check(names, h + OURS, 1, m.group(1), when, problems);
                check(names, h + "packetevents", standalone ? 1 : 0, m.group(1), when, problems);
            }
            if (players == 1) {
                report.append("- Pipeline ").append(when).append(": `").append(m.group(2)).append("`\n");
            }
        }
        if (players == 0) {
            problems.add(when + ": no players in the pipeline listing");
        }
    }

    private static void check(List<String> names, String handler, int expected, String player, String when,
                              List<String> problems) {
        int n = 0;
        for (String s : names) {
            if (s.equals(handler)) {
                n++;
            }
        }
        if (n != expected) {
            problems.add(when + ": " + player + " has " + n + "x " + handler + " (expected " + expected + "): "
                    + names);
        }
    }

    /** The server process's thread names (Linux /proc, cut to 15 characters by the kernel), sorted. */
    static List<String> names(TestServer server) throws IOException {
        Path tasks = Paths.get("/proc", Long.toString(server.pid()), "task");
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(tasks)) {
            return out;
        }
        try (java.util.stream.Stream<Path> s = Files.list(tasks)) {
            for (Path t : (Iterable<Path>) s::iterator) {
                try {
                    out.add(new String(Files.readAllBytes(t.resolve("comm")), StandardCharsets.UTF_8).trim());
                } catch (IOException gone) {
                    // the thread ended while listing
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** Names in {@code after} beyond those in {@code before} (a multiset difference). */
    static List<String> added(List<String> before, List<String> after) {
        List<String> rest = new ArrayList<>(after);
        for (String b : before) {
            rest.remove(b);
        }
        return rest;
    }
}
