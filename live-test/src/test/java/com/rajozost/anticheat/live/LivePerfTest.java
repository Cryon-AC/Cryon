package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.Walker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B4: the platform layer's cost on a real server (PacketEvents decoding, Bukkit block lookups, Anti-ESP, alerts), which
 * {@code ServerLoadTest} does not cover. The same bot load runs twice, on plain Paper and on Paper with PacketEvents and
 * the plugin; the server's CPU per thread group comes from {@code /proc/<pid>/task}. Runs with
 * {@code -Dlive.scenario=perf} (docs/LIVE-TEST.md). {@code -Dlive.perf.clients=340,754,763,769} gives the pairs those
 * protocols in turn, through ViaVersion on {@code live.java17}; {@code -Dlive.perf.via=true} the same server for 1.8.9
 * bots alone, to compare them with.
 */
class LivePerfTest {

    /**
     * Fails only far above today's cost (2026-12-19, 40 bots: +22 % of a core without JIT, +2.2 ms per tick on the
     * main thread): the plugin's extra server CPU, in % of one core, at the default load.
     */
    private static final double MAX_EXTRA_CORE_PERCENT = 60.0D;
    /** And its extra main-thread CPU per server tick, in ms. */
    private static final double MAX_EXTRA_MAIN_MS_PER_TICK = 5.0D;

    private static final long CLOCK_TICKS = 100L; // USER_HZ on Linux

    /**
     * The same on a modern server (Paper 1.21.11): pairs of 1.21.11 clients that walk and hit each other, on plain Paper
     * (no plugin) and with the engine. Runs with
     * {@code -Dlive.scenario=modernperf -Dlive.modernJava=<Java 21>}.
     */
    @Test
    void modernPerf() throws Exception {
        if (!"modernperf".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        int bots = Integer.getInteger("live.perf.bots", 40);
        int seconds = Integer.getInteger("live.perf.seconds", 30);
        Run off = Boolean.parseBoolean(System.getProperty("live.perf.baseline", "true"))
                ? modernRun(TestServer.modern(dir.resolve("perf-off"), cache, java, null), bots, seconds) : new Run();
        Run on = modernRun(TestServer.modern(dir.resolve("perf-on"), cache, java, plugin)
                .jvmArg("-Dcryon.modernServer=true"), bots, seconds);
        StringBuilder r = new StringBuilder(String.format(Locale.ROOT, "## Live-ydelse, Paper 1.21.11: %d klienter i "
                + "kamp, %d s målt%n%n| Tråde | Uden | Med | Forskel |%n|---|---:|---:|---:|%n", bots, seconds));
        for (String g : on.cpu.keySet()) {
            double a = off.cpu.getOrDefault(g, 0.0D);
            r.append(String.format(Locale.ROOT, "| %s | %.0f | %.0f | %+.0f |%n", g, a, on.cpu.get(g),
                    on.cpu.get(g) - a));
        }
        r.append(String.format(Locale.ROOT, "%nRSS: uden %d MB, med %d MB%n", off.rssMb, on.rssMb));
        Files.write(dir.resolve("live-modernperf-report.md"), r.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(r);
    }

    private static Run modernRun(TestServer server, int bots, int seconds) throws Exception {
        Run run = new Run();
        List<ModernClient> list = new ArrayList<>();
        try {
            server.jvmArg("-Dlive.spawn.y=-60");
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            for (int i = 0; i < bots; i++) {
                list.add(new ModernClient("127.0.0.1", server.port, "ModernPerf" + i));
                Thread.sleep(150);
            }
            Thread.sleep(5000);
            for (int i = 0; i < bots; i++) {
                int pair = i / 2;
                server.command("effect give ModernPerf" + i + " minecraft:resistance infinite 255 true");
                server.command(String.format(Locale.ROOT, "tp ModernPerf%d %.1f -60 %.1f", i,
                        pair % 6 * 16 + 0.5 + i % 2 * 2, pair / 6 * 16 + 0.5));
            }
            Thread.sleep(3000);
            for (ModernClient c : list) {
                int n = Integer.parseInt(c.name.substring("ModernPerf".length()));
                c.fight("ModernPerf" + (n ^ 1));
            }
            Thread.sleep(20_000);
            Map<String, Long> t0 = threads(server.pid());
            long n0 = System.nanoTime();
            Thread.sleep(seconds * 1000L);
            Map<String, Long> t1 = threads(server.pid());
            double wall = (System.nanoTime() - n0) / 1e9;
            run.rssMb = rssMb(server.pid());
            double total = 0.0D;
            for (Map.Entry<String, Long> e : t1.entrySet()) {
                double ms = (e.getValue() - t0.getOrDefault(e.getKey(), 0L)) * 1000.0D / CLOCK_TICKS / wall;
                run.cpu.put(e.getKey(), ms);
                total += ms;
            }
            run.cpu.put("I alt", total);
            int hits = 0;
            for (ModernClient c : list) {
                hits += c.hits();
                if (c.closed() != null) {
                    System.out.println(c.name + " closed: " + c.closed());
                }
            }
            System.out.println("hits " + hits);
        } finally {
            for (ModernClient c : list) {
                c.disconnect();
            }
            server.close();
        }
        return run;
    }

    @Test
    void perf() throws Exception {
        if (!"perf".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        int bots = Integer.getInteger("live.perf.bots", 40);
        int seconds = Integer.getInteger("live.perf.seconds", 30);
        int[] clients = Arrays.stream(System.getProperty("live.perf.clients", "47").split(","))
                .mapToInt(Integer::parseInt).toArray();
        boolean via = Boolean.getBoolean("live.perf.via") || Arrays.stream(clients).anyMatch(c -> c != 47);
        if (via) {
            java = Paths.get(System.getProperty("live.java17",
                    Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        }

        // -Dlive.perf.baseline=false skips the plain-Paper run (profiling the plugin only).
        Run off = Boolean.parseBoolean(System.getProperty("live.perf.baseline", "true"))
                ? run(server(dir.resolve("perf-off"), cache, java, null, via), bots, clients, seconds, false) : new Run();
        Run on = run(server(dir.resolve("perf-on"), cache, java, plugin, via), bots, clients, seconds, true);

        StringBuilder r = new StringBuilder();
        r.append(String.format(Locale.ROOT, "## Live-ydelse (B4): %d bots i kamp (protokol %s), %d s målt%n%n", bots,
                Arrays.toString(clients), seconds));
        if (on.cpu.isEmpty()) {
            r.append("Ingen /proc her: kun `/ac perf` nedenfor.\n");
        } else {
            r.append("Serverens CPU i ms pr. sekund (1000 = én kerne). Uden = ren Paper, med = PacketEvents + plugin.\n\n");
            r.append("| Tråde | Uden | Med | Forskel |\n|---|---:|---:|---:|\n");
            for (String g : on.cpu.keySet()) {
                double a = off.cpu.getOrDefault(g, 0.0D);
                double b = on.cpu.get(g);
                r.append(String.format(Locale.ROOT, "| %s | %.0f | %.0f | %+.0f |%n", g, a, b, b - a));
            }
            r.append(String.format(Locale.ROOT, "%nServer thread pr. tick: uden %.2f ms, med %.2f ms. "
                    + "Hukommelse (RSS): uden %d MB, med %d MB.%n", off.mainMsPerTick(), on.mainMsPerTick(),
                    off.rssMb, on.rssMb));
            double shown = on.perfMainMs();
            if (shown >= 0.0D && !off.cpu.isEmpty()) {
                // /ac perf times the plugin's main-thread work as wall time (waiting for its drain lanes included).
                r.append(String.format(Locale.ROOT, "Main-tråden: målt ekstra %.2f ms pr. tick, `/ac perf` viser "
                        + "%.2f ms pr. tick.%n", on.mainMsPerTick() - off.mainMsPerTick(), shown));
            }
        }
        r.append("\n<details><summary>/ac perf og /ac perf detail</summary>\n\n```\n");
        for (String line : on.perf) {
            r.append(line).append('\n');
        }
        r.append("```\n</details>\n");
        Files.write(dir.resolve("live-perf-report.md"), r.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(r);

        if (!on.cpu.isEmpty()) {
            // JIT is left out: compiling the plugin's code is a warm-up cost, not a steady one.
            double extra = (on.cpu.get("I alt") - on.cpu.get("JIT") - off.cpu.getOrDefault("I alt", 0.0D)
                    + off.cpu.getOrDefault("JIT", 0.0D)) / 10.0D;
            double extraMain = on.mainMsPerTick() - off.mainMsPerTick();
            assertTrue(extra <= MAX_EXTRA_CORE_PERCENT, String.format(Locale.ROOT,
                    "the plugin added %.0f %% of a core (limit %.0f %%)", extra, MAX_EXTRA_CORE_PERCENT));
            assertTrue(extraMain <= MAX_EXTRA_MAIN_MS_PER_TICK, String.format(Locale.ROOT,
                    "the plugin added %.2f ms per tick on the main thread (limit %.1f)", extraMain,
                    MAX_EXTRA_MAIN_MS_PER_TICK));
        }
    }

    static final class Run {
        final Map<String, Double> cpu = new LinkedHashMap<>();
        final List<String> perf = new ArrayList<>();
        long rssMb;

        double mainMsPerTick() {
            return cpu.getOrDefault("Server thread", 0.0D) / 20.0D;
        }

        /** The main thread's average per tick in {@code /ac perf}, or -1. */
        double perfMainMs() {
            for (String line : perf) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("main thread per server tick: avg ([0-9.]+) ms").matcher(line);
                if (m.find()) {
                    return Double.parseDouble(m.group(1));
                }
            }
            return -1.0D;
        }
    }

    private static TestServer server(Path dir, Path cache, Path java, Path plugin, boolean via) throws Exception {
        TestServer server = new TestServer(dir, cache, java, plugin);
        return via ? server.via(cache) : server;
    }

    private static Bot bot(String name, long seed, Bot.Script script, int protocol) {
        return protocol == 47 ? new Bot(name, seed, script) : new ModernBot(name, seed, script, protocol);
    }

    /** Fighter/target pairs 16 blocks apart (most see each other: tracking, Anti-ESP), then a measured window. */
    private static Run run(TestServer server, int bots, int[] clients, int seconds, boolean plugin) throws Exception {
        Run run = new Run();
        List<Bot> list = new ArrayList<>();
        try {
            server.start(null);
            int pairs = Math.max(1, bots / 2);
            long seed = 0xBEEF;
            for (int i = 0; i < pairs; i++) {
                String a = "PerfFighter" + i;
                String t = "PerfTarget" + i;
                double x = (i % 6) * 16 + 0.5;
                double z = (i / 6) * 16 + 0.5;
                int client = clients[i % clients.length];
                Bot fb = bot(a, seed++, new Fighter(t), client);
                Walker w = new Walker(x + 3.0D, z, 3);
                w.inventory = false;
                Bot tb = bot(t, seed++, w, client);
                for (Bot b : new Bot[] {fb, tb}) {
                    for (int k = 0; k < pairs; k++) {
                        b.knowPlayer("PerfFighter" + k);
                        b.knowPlayer("PerfTarget" + k);
                    }
                    b.connect("127.0.0.1", server.port);
                    list.add(b);
                    Thread.sleep(60);
                }
                server.command(String.format(Locale.ROOT, "tp %s %.1f 4 %.1f", a, x, z));
                server.command(String.format(Locale.ROOT, "tp %s %.1f 4 %.1f", t, x + 3.0D, z));
            }
            long until = System.nanoTime() + 30_000_000_000L;
            while (System.nanoTime() < until && !list.stream().allMatch(b -> b.spawned || !b.connected())) {
                Thread.sleep(100);
            }
            for (Bot b : list) {
                server.command("effect " + b.name + " 11 100000 255 true");
            }
            Thread.sleep(3000);
            for (Bot b : list) {
                b.go = true;
            }
            Thread.sleep(15_000); // warm-up: JIT, chunk sending, first fights
            int from = server.lines();
            if (plugin) {
                server.command("ac perf reset");
                server.command("ac perf detail"); // measures every check for 30 s, inside the window
            }
            Map<String, Long> t0 = threads(server.pid());
            long n0 = System.nanoTime();
            Thread.sleep(seconds * 1000L);
            Map<String, Long> t1 = threads(server.pid());
            double wall = (System.nanoTime() - n0) / 1e9;
            run.rssMb = rssMb(server.pid());
            if (plugin) {
                server.command("ac perf");
                Thread.sleep(Math.max(1500L, 33_000L - seconds * 1000L));
                for (String line : server.output(from)) {
                    run.perf.add(line.replaceAll("\u00a7.", "").replaceFirst("^\\[\\d\\d:\\d\\d:\\d\\d INFO\\]: ", ""));
                }
            }
            if (!t0.isEmpty()) {
                double total = 0.0D;
                for (Map.Entry<String, Long> e : t1.entrySet()) {
                    double ms = (e.getValue() - t0.getOrDefault(e.getKey(), 0L)) * 1000.0D / CLOCK_TICKS / wall;
                    run.cpu.put(e.getKey(), ms);
                    total += ms;
                }
                run.cpu.put("I alt", total);
            }
        } finally {
            for (Bot b : list) {
                b.go = false;
                b.disconnect();
            }
            server.close();
        }
        return run;
    }

    /** CPU clock ticks (user + system) per thread group: main, Netty, the plugin's own threads, GC, the rest. */
    private static Map<String, Long> threads(long pid) throws IOException {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String g : new String[] {"Server thread", "Netty (netværk)", "Cryon-tråde", "GC", "JIT", "Andre"}) {
            m.put(g, 0L);
        }
        Path tasks = Paths.get("/proc/" + pid + "/task");
        if (pid < 0 || !Files.isDirectory(tasks)) {
            return new LinkedHashMap<>();
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(tasks)) {
            for (Path t : ds) {
                String stat;
                try {
                    stat = new String(Files.readAllBytes(t.resolve("stat")), StandardCharsets.UTF_8);
                } catch (IOException gone) {
                    continue; // the thread ended
                }
                int open = stat.indexOf('(');
                int close = stat.lastIndexOf(')');
                String name = stat.substring(open + 1, close);
                String[] f = stat.substring(close + 2).split(" ");
                long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]); // utime, stime (fields 14, 15)
                m.merge(group(name), ticks, Long::sum);
            }
        }
        return m;
    }

    /** Linux keeps 15 characters of a thread name. */
    private static String group(String name) {
        if (name.equals("Server thread")) {
            return "Server thread";
        }
        if (name.startsWith("Netty")) {
            return "Netty (netværk)";
        }
        if (name.startsWith("Cryon")) {
            return "Cryon-tråde";
        }
        if (name.startsWith("GC") || name.startsWith("G1") || name.startsWith("Gang worker")
                || name.startsWith("Concurrent") || name.startsWith("VM Thread")) {
            return "GC";
        }
        if (name.startsWith("C1 ") || name.startsWith("C2 ")) {
            return "JIT";
        }
        return "Andre";
    }

    private static long rssMb(long pid) {
        try {
            for (String line : Files.readAllLines(Paths.get("/proc/" + pid + "/status"))) {
                if (line.startsWith("VmRSS:")) {
                    return Long.parseLong(line.replaceAll("\\D", "")) / 1024L;
                }
            }
        } catch (IOException | RuntimeException e) {
            return -1L;
        }
        return -1L;
    }
}
