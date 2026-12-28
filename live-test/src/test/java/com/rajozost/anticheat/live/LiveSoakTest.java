package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Load and stability of the whole plugin on a real 1.8.8 server: a crowd that fights for a long time, without and with
 * {@code /cryon record on}, players who come and go, reloads, and the disk limit of the recordings. After each phase
 * everyone has left, so what is still in memory is a leak. {@code -Dlive.scenario=soak}, {@code -Dlive.soak.bots},
 * {@code -Dlive.soak.seconds} (each fight), {@code -Dlive.soak.phases=plain,record,churn,reload,disk}
 * (docs/LIVE-TEST.md).
 */
class LiveSoakTest {

    /** One per connection, so one left after everyone is gone was not let go. */
    private static final String[] PER_PLAYER = {"com.rajozost.anticheat.spigot.Session",
            "com.rajozost.anticheat.core.PlayerContext", "com.rajozost.anticheat.replay.ContinuousRecorder",
            "com.rajozost.anticheat.replay.ReplayRecorder"};
    /** Cryon's and the helper's, and the last instances the server's scheduler remembers. */
    private static final int MAX_LOADERS = 4;
    /** The smallest limit {@code recording.max-disk-mb} takes. */
    private static final int DISK_LIMIT_MB = 50;

    private static final int RELOADS = Integer.getInteger("live.soak.reloads", 3);

    private final StringBuilder report = new StringBuilder();
    private final List<String> problems = new ArrayList<>();
    private TestServer server;
    private Path java;
    private int size;
    private int seconds;

    @Test
    void soak() throws Exception {
        if (!"soak".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        size = Integer.getInteger("live.soak.bots", 40);
        seconds = Integer.getInteger("live.soak.seconds", 120);
        List<String> phases = Arrays.asList(
                System.getProperty("live.soak.phases", "plain,record,churn,reload,disk").split(","));
        try (TestServer s = new TestServer(dir.resolve("server-soak"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server = s;
            // Every GC clears the soft references, so what is left in memory is held for good.
            s.jvmArg("-XX:SoftRefLRUPolicyMSPerMB=0").jvmArg("-Dlive.join.delay=0").helper(Paths.get(System.getProperty("live.helper")));
            if (Boolean.getBoolean("live.soak.everyAddress")) {
                s.everyAddress();
            }
            s.start(null);
            report.append(String.format(Locale.ROOT, "## Soak: %d bots, %d s per fight%n%n", size, seconds));
            for (String phase : phases) {
                run(phase);
            }
            flags();
            for (String e : LiveServerTest.pluginErrors(s.output(0))) {
                problems.add("server log: " + e);
            }
        } finally {
            report.append("\nProblems: ").append(problems.isEmpty() ? "none" : "\n- " + String.join("\n- ", problems))
                    .append('\n');
            Files.write(dir.resolve("live-soak-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println(report);
        }
        assertTrue(problems.isEmpty(), () -> String.join("\n", problems));
    }

    private void run(String phase) throws Exception {
        report.append("### ").append(phase).append("\n\n");
        switch (phase) {
            case "plain":
                fight();
                break;
            case "record":
                record(true);
                fight();
                record(false);
                break;
            case "churn":
                churn();
                break;
            case "reload":
                reload();
                break;
            case "disk":
                disk();
                break;
            default:
                throw new IllegalArgumentException(phase);
        }
        leftBehind(phase);
    }

    // ---- phases ----------------------------------------------------------------------------------------------------

    private void fight() throws Exception {
        try (Crowd crowd = new Crowd(server, "Soak", size).fight()) {
            Thread.sleep(15_000); // warm-up
            measure(crowd, seconds);
            stillThere(crowd);
        }
    }

    /** A tenth of the crowd leaves and comes back again and again while the rest fight, everything recorded. */
    private void churn() throws Exception {
        record(true);
        try (Crowd crowd = new Crowd(server, "Churn", size).fight()) {
            startWindow();
            int batch = Math.max(2, size / 10);
            int logins = 0;
            for (long end = System.nanoTime() + seconds * 1_000_000_000L; System.nanoTime() < end; logins += batch) {
                crowd.rejoin(batch);
            }
            report.append(logins).append(" logins; ");
            endWindow();
            stillThere(crowd);
        }
        record(false);
    }

    /** {@code /cryon reload} while everyone fights, then the whole server's {@code /reload}. */
    private void reload() throws Exception {
        record(true);
        try (Crowd crowd = new Crowd(server, "Reload", size).fight()) {
            command("liveticks reset", "LIVETICKS");
            for (int i = 0; i < 20; i++) {
                server.command("cryon reload");
                Thread.sleep(500);
            }
            report.append("20 x /cryon reload; ").append(ticks()).append('\n');
            stillThere(crowd);
            int followed = sessions("Reload");
            if (followed != size) {
                problems.add("/cryon reload: only " + followed + " of " + size + " players are followed");
            }
            for (int i = 0; i < RELOADS; i++) {
                command("reload", "Reload complete");
                Thread.sleep(5000);
            }
            stillThere(crowd);
            report.append(RELOADS).append(" x /reload: ").append(crowd.gone().size()).append(" of ").append(size)
                    .append(" players thrown out\n");
        }
        // Whoever joins afterwards is checked as before.
        try (Crowd crowd = new Crowd(server, "After", size).fight()) {
            int followed = sessions("After");
            if (followed != size) {
                problems.add("after /reload: only " + followed + " of " + size + " new players are followed");
            }
            stillThere(crowd);
        }
        record(false);
    }

    /** The folder never holds more than its limit, however much is recorded. */
    private void disk() throws Exception {
        Path config = server.dataFolder().resolve("config.yml");
        String text = new String(Files.readAllBytes(config), StandardCharsets.UTF_8);
        Files.write(config, text.replaceFirst("max-disk-mb: \\d+", "max-disk-mb: " + DISK_LIMIT_MB)
                .getBytes(StandardCharsets.UTF_8));
        server.command("cryon reload");
        record(true);
        long most = 0L;
        long written = 0L;
        long before = folderBytes();
        try (Crowd crowd = new Crowd(server, "Disk", size).fight()) {
            long rejoin = System.nanoTime();
            for (long end = System.nanoTime() + seconds * 1_000_000_000L; System.nanoTime() < end; Thread.sleep(20)) {
                long now = folderBytes();
                written += Math.max(0L, now - before);
                before = now;
                most = Math.max(most, now);
                if (System.nanoTime() - rejoin > 10_000_000_000L) {
                    rejoin = System.nanoTime();
                    crowd.rejoin(size / 4);
                }
            }
            stillThere(crowd);
        }
        report.append(String.format(Locale.ROOT, "wrote %.1f MB, at most %.2f MB at once, limit %d%n",
                written / 1048576.0D, most / 1048576.0D, DISK_LIMIT_MB));
        if (most > (long) DISK_LIMIT_MB << 20) {
            problems.add("the recordings took " + most + " bytes, over the limit");
        }
        record(false);
    }

    /** Every bot is honest. */
    private void flags() throws Exception {
        Map<String, Integer> byRule = new TreeMap<>();
        Path log = server.dataFolder().resolve("violations.log");
        if (Files.exists(log)) {
            for (Violations.Entry e : Violations.read(log).entries) {
                byRule.merge(e.check + (e.confirmed ? " confirmed" : ""), 1, Integer::sum);
            }
        }
        report.append("Flags on the bots, all honest: ").append(byRule).append('\n');
    }

    // ---- measuring -------------------------------------------------------------------------------------------------

    private void measure(Crowd crowd, int seconds) throws Exception {
        startWindow();
        int hits = crowd.hits();
        long disk = folderBytes();
        Map<String, Long> t0 = ServerCpu.threads(server.pid());
        long[] m0 = ServerCpu.machine();
        long n0 = System.nanoTime();
        Thread.sleep(seconds * 1000L);
        Map<String, Long> t1 = ServerCpu.threads(server.pid());
        long[] m1 = ServerCpu.machine();
        double wall = (System.nanoTime() - n0) / 1e9D;
        endWindow();
        report.append("CPU, ms per second:");
        for (Map.Entry<String, Long> e : t1.entrySet()) {
            report.append(String.format(Locale.ROOT, " %s %.0f,", e.getKey(),
                    (e.getValue() - t0.getOrDefault(e.getKey(), 0L)) * 1000.0D / ServerCpu.CLOCK_TICKS / wall));
        }
        report.append(String.format(Locale.ROOT, "%nMachine idle %.0f %%; %d hits; recordings %+.2f MB; RSS %d MB%n",
                100.0D * (m1[1] - m0[1]) / Math.max(1L, m1[0] - m0[0]), crowd.hits() - hits,
                (folderBytes() - disk) / 1048576.0D, ServerCpu.rssMb(server.pid())));
    }

    /** Starts what {@link #endWindow} reports: the ticks, and the plugin's share of them. */
    private void startWindow() throws Exception {
        command("liveticks reset", "LIVETICKS");
        server.command("ac perf reset");
    }

    private void endWindow() throws Exception {
        report.append(ticks()).append('\n');
        int from = server.lines();
        server.command("ac perf");
        server.waitFor(Pattern.compile("Heap \\(whole server\\)"), 10, from);
        for (String line : server.output(from)) {
            String plain = plain(line);
            if (plain.startsWith(" ")) {
                report.append(plain).append('\n');
            }
        }
    }

    /** A player the server threw out, or who lost the connection, while the phase ran. */
    private void stillThere(Crowd crowd) {
        for (String gone : crowd.gone()) {
            problems.add("thrown out: " + gone);
        }
    }

    private String ticks() throws Exception {
        String[] f = command("liveticks", "LIVETICKS").replaceFirst(".*LIVETICKS ", "").split(" ");
        return String.format("%s ticks, %s TPS, ms per tick: mean %s, median %s, p99 %s, max %s at %s; %s over 50 ms",
                f[0], f[1], f[2], f[3], f[4], f[5], f[7], f[6]);
    }

    /** The players {@code /cryon net} lists: those the plugin has a session for. */
    private int sessions(String prefix) throws Exception {
        int from = server.lines();
        server.command("cryon net");
        command("liveticks", "LIVETICKS");
        int n = 0;
        for (String line : server.output(from)) {
            Matcher more = Pattern.compile("\\.\\.\\. and (\\d+) more").matcher(line);
            n += plain(line).startsWith(" " + prefix) ? 1 : more.find() ? Integer.parseInt(more.group(1)) : 0;
        }
        return n;
    }

    /** Everyone is gone: a full GC, then what is left of what each connection had. */
    private void leftBehind(String phase) throws Exception {
        Thread.sleep(8000);
        // The first GCs run the finalizers (thread pools, jar files), and what those held goes with the next.
        for (int i = 0; i < 3; i++) {
            jcmd("GC.run");
            Thread.sleep(500);
        }
        Map<String, Long> live = new TreeMap<>();
        long bytes = 0L;
        for (String line : jcmd("GC.class_histogram")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 4 && f[0].endsWith(":")) {
                bytes += Long.parseLong(f[2]);
                live.merge(f[3], Long.parseLong(f[1]), Long::sum);
            }
        }
        long loaders = live.getOrDefault("org.bukkit.plugin.java.PluginClassLoader", 0L);
        report.append(String.format(Locale.ROOT, "Everyone gone: heap %.1f MB, plugin class loaders %d", bytes / 1048576.0D,
                loaders));
        if (loaders > MAX_LOADERS) {
            problems.add(phase + ": " + loaders + " plugin class loaders in memory: a /reload keeps the old plugin");
        }
        for (String type : PER_PLAYER) {
            long left = live.getOrDefault(type, 0L);
            report.append(", ").append(type.substring(type.lastIndexOf('.') + 1)).append(' ').append(left);
            // The server's scheduler keeps the last task it ran, and one of ours holds the session it was for.
            if (left > 1L) {
                problems.add(phase + ": " + left + " " + type + " still in memory after everyone left");
            }
        }
        report.append("\n\n");
        if (Boolean.getBoolean("live.soak.dump")) {
            Path dump = server.dir.resolveSibling("soak-" + phase + ".hprof").toAbsolutePath();
            Files.deleteIfExists(dump);
            jcmd("GC.heap_dump", dump.toString());
        }
    }

    private List<String> jcmd(String... what) throws IOException, InterruptedException {
        Path tool = java.toAbsolutePath().resolveSibling("jcmd");
        if (!Files.exists(tool)) {
            tool = Paths.get(System.getProperty("java.home"), "bin", "jcmd");
        }
        List<String> cmd = new ArrayList<>(Arrays.asList(tool.toString(), Long.toString(server.pid())));
        cmd.addAll(Arrays.asList(what));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                lines.add(line);
            }
        }
        p.waitFor();
        return lines;
    }

    // ---- the server ------------------------------------------------------------------------------------------------

    private void record(boolean on) throws Exception {
        command("cryon record " + (on ? "on" : "off"), "Recording every player: ");
    }

    /** Runs a console command and returns the first line of the answer that has {@code answer}. */
    private String command(String command, String answer) throws Exception {
        int from = server.lines();
        server.command(command);
        int at = server.waitFor(Pattern.compile(Pattern.quote(answer)), 60, from);
        return server.output(at).get(0);
    }

    private static String plain(String line) {
        return line.replaceAll("\u00a7.", "").replaceFirst("^\\[\\d\\d:\\d\\d:\\d\\d INFO\\]: ", "");
    }

    private long folderBytes() {
        File[] files = server.dataFolder().resolve("recordings").toFile().listFiles();
        long sum = 0L;
        for (File f : files == null ? new File[0] : files) {
            sum += f.length();
        }
        return sum;
    }
}
