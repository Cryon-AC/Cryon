package com.rajozost.anticheat.live;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A PaperSpigot 1.8.8 server (build 445), or Paper 1.21.11 ({@link #modern}), with the plugin (PacketEvents shaded in),
 * in its own process: a fresh flat world in offline mode on a free local port. The server jar, and the standalone PacketEvents 2.14.0 plugin for
 * {@link #standalonePacketEvents()}, are downloaded once into a cache folder and checked against their SHA-256.
 * Console commands go to the process's stdin; its output is kept for the test.
 */
public final class TestServer implements Closeable {

    public static final String PAPER_URL = "https://fill-data.papermc.io/v1/objects/"
            + "7ff6d2cec671ef0d95b3723b5c92890118fb882d73b7f8fa0a2cd31d97c55f86/paper-1.8.8-445.jar";
    public static final String PAPER_SHA256 = "7ff6d2cec671ef0d95b3723b5c92890118fb882d73b7f8fa0a2cd31d97c55f86";
    public static final String PACKETEVENTS_URL =
            "https://github.com/retrooper/packetevents/releases/download/v2.14.0/packetevents-spigot-2.14.0.jar";
    public static final String PACKETEVENTS_SHA256 = "060087c58ec268eae7dd0eb1f17ac3bea1eaadda1693414141ff64e506091bd7";

    /** ViaVersion 5.13.1 (GitHub release; needs Java 17+ on the server). */
    public static final String VIA_URL =
            "https://github.com/ViaVersion/ViaVersion/releases/download/5.13.1/ViaVersion-5.13.1.jar";
    public static final String VIA_SHA256 = "93ec06d08a0c7d7e8bc869125d24ce43f155057c3ab74d41d0f6e06095944676";
    /** ViaBackwards and ViaRewind (GitHub releases): 1.7 clients on the same server. */
    public static final String BACKWARDS_URL =
            "https://github.com/ViaVersion/ViaBackwards/releases/download/5.13.1/ViaBackwards-5.13.1.jar";
    public static final String BACKWARDS_SHA256 = "8dcec34eb9bb6bdd7cc474f0fe876f459538066694601372145108d041bf7739";
    /** Builds of 5.13.3 (Modrinth): the first with which a server from 26.3 on keeps a 1.21.2/1.21.3 client. */
    private static final String NEXT_VIA_URL =
            "https://cdn.modrinth.com/data/P1OZGk5p/versions/s20TxdAl/ViaVersion-5.13.3-SNAPSHOT.jar";
    private static final String NEXT_VIA_SHA256 = "ba9dfb25b4aa7f13301685efbf85572014bfa55ef561ca7d8f5f67650fbbb79a";
    private static final String NEXT_BACKWARDS_URL =
            "https://cdn.modrinth.com/data/NpvuJQoq/versions/CXaSpNeU/ViaBackwards-5.13.3-SNAPSHOT.jar";
    private static final String NEXT_BACKWARDS_SHA256 =
            "ad57873d3485f27ecb3140996d778baf0d4d65671246f2d79d7b156c6cc9fd98";
    public static final String REWIND_URL =
            "https://github.com/ViaVersion/ViaRewind/releases/download/4.2.1/ViaRewind-4.2.1.jar";
    public static final String REWIND_SHA256 = "6a3e948325025d521c881fc1be55aca4069ad58e1e8eca00aea90f0c2d4f74a6";
    /** The newest release of Grim that runs on 1.8.8; it needs Java 17. */
    private static final String GRIM_URL =
            "https://cdn.modrinth.com/data/LJNGWSvH/versions/G9nzusTV/grimac-bukkit-2.3.75.jar";
    private static final String GRIM_SHA256 = "d5d0a8e9377273a14d8c42c43429265cdee729d912207c97640e0f7d6a764567";
    /** A modern server colors its console. */
    private static final Pattern COLOR = Pattern.compile("\u001b\\[[0-9;]*m");
    public final Path dir;
    public final int port;
    private final Path java;
    private final Path serverJar;
    private final Path packetEvents;
    private final Path plugin;
    /** LiveHelper (spawn on join, a slow join, respawn at spawn), or null. */
    private Path helper;
    /** Also install the standalone PacketEvents plugin (another plugin's own PacketEvents next to ours). */
    private boolean standalonePacketEvents;
    /** A data folder under the plugin's old name, holding {@link #OLD_MARKER}: the rename must move it. */
    private boolean oldDataFolder;
    public static final String OLD_MARKER = "moved-from-anticheat189.txt";
    /** JVM options of this server, before {@code -jar}. */
    private String layers = "";
    private final Map<String, String> files = new LinkedHashMap<>();
    private final List<String> jvmArgs = new ArrayList<>();
    private Process process;
    private BufferedWriter stdin;
    private final List<String> output = new ArrayList<>();
    private PrintWriter outputFile;

    public TestServer(Path dir, Path cache, Path java, Path plugin) throws IOException, InterruptedException {
        this.dir = dir;
        this.java = java;
        this.plugin = plugin;
        Files.createDirectories(cache);
        Path paperclip = download(PAPER_URL, PAPER_SHA256, cache.resolve("paper-1.8.8-445.jar"));
        packetEvents = download(PACKETEVENTS_URL, PACKETEVENTS_SHA256, cache.resolve("packetevents-spigot-2.14.0.jar"));
        serverJar = cache.resolve("cache").resolve("patched_1.8.8.jar");
        if (!Files.exists(serverJar)) {
            // Paperclip downloads the vanilla 1.8.8 server from Mojang and patches it once.
            Process p = new ProcessBuilder(java.toString(), "-Dpaperclip.patchonly=true", "-jar",
                    paperclip.toString()).directory(cache.toFile()).inheritIO().start();
            if (!p.waitFor(5, TimeUnit.MINUTES) || p.exitValue() != 0 || !Files.exists(serverJar)) {
                throw new IOException("paperclip could not patch the server jar");
            }
        }
        port = freePort();
    }

    private TestServer(Path dir, Path java, Path plugin, Path serverJar, String repo) throws IOException {
        this.dir = dir;
        this.java = java;
        this.plugin = plugin;
        this.serverJar = serverJar;
        this.packetEvents = null;
        this.port = freePort();
        jvmArgs.add("-DbundlerRepoDir=" + repo);
    }

    /** A Paper {@code jar} of {@link ModernServer} with the plugin, in the same kind of fresh flat world. */
    static TestServer modern(Path dir, Path java, Path plugin, Path jar, Path repo) throws IOException {
        return new TestServer(dir, java, plugin, jar.toAbsolutePath(), repo.toAbsolutePath().toString());
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    /** Listens on every address, as a server with an empty {@code server-ip} (the default is 127.0.0.1 alone). */
    public TestServer everyAddress() {
        address = "";
        return this;
    }

    /** One more file of the server's folder, written at each start. */
    TestServer file(String path, String text) {
        files.put(path, text);
        return this;
    }

    /** What its flat world is made of ({@code generator-settings}). */
    TestServer layers(String json) {
        layers = json;
        return this;
    }

    /** One more JVM option for the server. */
    public TestServer jvmArg(String arg) {
        jvmArgs.add(arg);
        return this;
    }

    /** Runs at {@code address}, behind a command that puts it there ({@code TcpLines.onServer}). */
    public TestServer at(String address, List<String> command) {
        this.address = address;
        this.launcher = command;
        return this;
    }

    /** Downloads {@code url} to {@code target} unless it is already there with the right hash. */
    public static Path download(String url, String sha256, Path target) throws IOException {
        if (Files.exists(target) && sha256(target).equals(sha256)) {
            return target;
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".part");
        URL u = new URL(url);
        for (int redirects = 0; redirects < 5; redirects++) {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(30_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("User-Agent", "anticheat-189-live-test");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                u = new URL(u, c.getHeaderField("Location"));
                continue;
            }
            if (code != 200) {
                throw new IOException("HTTP " + code + " for " + u);
            }
            try (InputStream in = c.getInputStream()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            String got = sha256(tmp);
            if (!got.equals(sha256)) {
                Files.delete(tmp);
                throw new IOException("SHA-256 mismatch for " + url + ": " + got);
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        }
        throw new IOException("too many redirects for " + url);
    }

    static String sha256(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Files.readAllBytes(file));
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Starts with {@code plugins/AntiCheat189/} (the plugin's folder before it was named Cryon) and its config.yml. */
    public TestServer oldDataFolder(String config) {
        this.oldDataFolder = true;
        this.oldConfig = config;
        return this;
    }

    /** Also installs the standalone PacketEvents plugin, as on a server where another plugin needs it. */
    public TestServer standalonePacketEvents() {
        this.standalonePacketEvents = true;
        return this;
    }

    /** Also installs ViaVersion (downloaded into {@code cache}), for 1.9+ clients. The server must run on Java 17+. */
    public TestServer via(Path cache) throws IOException {
        via.add(download(VIA_URL, VIA_SHA256, cache.resolve("ViaVersion-5.13.1.jar")));
        return this;
    }

    /** Also installs {@code jar}. */
    TestServer also(Path jar) {
        others.add(jar);
        return this;
    }

    /** Also installs Grim, another anticheat. The server must run on Java 17+. */
    TestServer grim(Path cache) throws IOException {
        return also(download(GRIM_URL, GRIM_SHA256, cache.resolve("grimac-bukkit-2.3.75.jar")));
    }

    /** Lets commands summon mobs: the 1.8 server refuses those of a kind that server.properties switches off. */
    public void mobs() {
        mobs = true;
    }

    /** After {@link #via}: also installs ViaBackwards and ViaRewind, for 1.7 clients. */
    public TestServer rewind(Path cache) throws IOException {
        backwards(cache);
        via.add(download(REWIND_URL, REWIND_SHA256, cache.resolve("ViaRewind-4.2.1.jar")));
        return this;
    }

    /** After {@link #via}: also installs ViaBackwards, for clients older than the server. */
    TestServer backwards(Path cache) throws IOException {
        via.add(download(BACKWARDS_URL, BACKWARDS_SHA256, cache.resolve("ViaBackwards-5.13.1.jar")));
        return this;
    }

    /** Instead of {@link #via} and {@link #backwards}: both in their next release. */
    TestServer nextVia(Path cache) throws IOException {
        via.add(download(NEXT_VIA_URL, NEXT_VIA_SHA256, cache.resolve("ViaVersion-5.13.3+1186.jar")));
        via.add(download(NEXT_BACKWARDS_URL, NEXT_BACKWARDS_SHA256, cache.resolve("ViaBackwards-5.13.3+698.jar")));
        return this;
    }

    /** Behind a Velocity, which gets the ViaVersion plugins instead. */
    TestServer behindVelocity(Path cache) throws IOException {
        proxy = new VelocityProxy(dir.resolve("velocity"), cache, java, freePort(), port);
        return this;
    }

    /** Where a client joins. */
    public int joinPort() {
        return proxy == null ? port : proxy.port;
    }

    /** Commands go through it. */
    public TestServer dialect(UnaryOperator<String> dialect) {
        this.dialect = dialect;
        return this;
    }

    private UnaryOperator<String> dialect = UnaryOperator.identity();
    private String oldConfig;
    /** {@code server-ip}: where the server listens. */
    private String address = "127.0.0.1";
    private List<String> launcher = new ArrayList<>();
    private final List<Path> via = new ArrayList<>();
    private final List<Path> others = new ArrayList<>();
    private boolean mobs;
    private boolean visited;
    private VelocityProxy proxy;

    /** Also loads the LiveHelper plugin (a spawn plugin and slow join handlers, as on a real server). */
    public TestServer helper(Path jar) {
        this.helper = jar;
        return this;
    }

    /** Writes a fresh server folder (old world and plugin data removed) and starts the server. */
    public void start(String extraPluginConfig) throws IOException, InterruptedException {
        if (Files.exists(dir)) {
            try (Stream<Path> s = Files.walk(dir)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        Path plugins = dir.resolve("plugins");
        Files.createDirectories(plugins.resolve("bStats"));
        if (plugin != null) {
            // Without the plugin the server is plain Paper (the baseline the platform layer is measured against).
            Files.copy(plugin, plugins.resolve(plugin.getFileName()));
        }
        if (oldDataFolder) {
            Files.createDirectories(plugins.resolve("AntiCheat189"));
            Files.write(plugins.resolve("AntiCheat189").resolve(OLD_MARKER), "old".getBytes(StandardCharsets.UTF_8));
            write("plugins/AntiCheat189/config.yml", oldConfig);
        }
        if (standalonePacketEvents) {
            Files.copy(packetEvents, plugins.resolve("packetevents-spigot-2.14.0.jar"));
        }
        if (helper != null) {
            Files.copy(helper, plugins.resolve(helper.getFileName()));
        }
        if (proxy != null) {
            write("config/paper-global.yml", VelocityProxy.paperConfig());
        }
        for (Path jar : proxy == null ? via : Collections.<Path>emptyList()) {
            Files.copy(jar, plugins.resolve(jar.getFileName()));
        }
        for (Path jar : others) {
            Files.copy(jar, plugins.resolve(jar.getFileName()));
        }
        write("eula.txt", "eula=true\n");
        write("server.properties", String.join("\n",
                "online-mode=false",
                "white-list=false", // on by default from 26.3
                "server-ip=" + address,
                "server-port=" + port,
                "level-type=FLAT",
                "generator-settings=" + layers,
                "generate-structures=false",
                "spawn-protection=0",
                "spawn-monsters=" + mobs,
                "spawn-animals=" + mobs,
                "spawn-npcs=false",
                "difficulty=0",
                "gamemode=0",
                "max-players=500",
                "view-distance=4",
                "allow-nether=false",
                "snooper-enabled=false",
                "announce-player-achievements=false",
                "network-compression-threshold=256",
                "allow-flight=true",
                "motd=Cryon live test",
                // The 1.8 server's Netty 4.0 epoll transport cannot read buffers on Java 17+ (ViaVersion needs it).
                "use-native-transport=" + (via.isEmpty() && others.isEmpty()), ""));
        write("bukkit.yml", "settings:\n  allow-end: false\n  connection-throttle: -1\n"
                + "ticks-per:\n  autosave: 0\n");
        write("plugins/bStats/config.yml", "enabled: false\n");
        for (Map.Entry<String, String> file : files.entrySet()) {
            write(file.getKey(), file.getValue());
        }
        if (extraPluginConfig != null) {
            Files.createDirectories(plugins.resolve("Cryon"));
            write("plugins/Cryon/config.yml", extraPluginConfig);
        }
        outputFile = new PrintWriter(Files.newBufferedWriter(dir.resolve("console.log"), StandardCharsets.UTF_8), true);
        List<String> cmd = new ArrayList<>(launcher);
        cmd.addAll(Arrays.asList(java.toString(), "-Xms1G", "-Xmx1G", "-XX:+UseG1GC",
                "-Dfile.encoding=UTF-8"));
        cmd.addAll(jvmArgs);
        String extra = System.getProperty("live.serverArgs", "").trim();
        if (!extra.isEmpty()) {
            // Extra JVM options for the server, e.g. a flight recording: -Dlive.serverArgs=-XX:StartFlightRecording=...
            cmd.addAll(Arrays.asList(extra.split("\\s+")));
        }
        cmd.addAll(Arrays.asList("-jar", serverJar.toString(), "nogui"));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().remove("_JAVA_OPTIONS");
        pb.environment().remove("JAVA_TOOL_OPTIONS");
        process = pb.start();
        stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    synchronized (output) {
                        output.add(COLOR.matcher(line).replaceAll(""));
                    }
                    outputFile.println(line);
                }
            } catch (IOException ignored) {
                // process ended
            }
        }, "server-output");
        reader.setDaemon(true);
        reader.start();
        waitFor(Pattern.compile("Done \\(.*\\)! For help"), 180);
        if (proxy != null) {
            proxy.start(via);
        } else if (!via.isEmpty()) {
            // ViaVersion reads the server's version in the first tick after that; until then it refuses newer clients.
            waitFor(Pattern.compile("ViaVersion detected server version"), 60);
        }
        if (visited) {
            visit();
        }
    }

    private void write(String file, String text) throws IOException {
        Path f = dir.resolve(file);
        Files.createDirectories(f.getParent());
        Files.write(f, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A 1.8 player joins and leaves right after the start. The first one on a modern server waits seconds for it in the
     * configuration phase, whose keep-alives ViaVersion does not answer for a 1.8 client, and the server then ends its
     * connection (without Cryon too). Later ones are let in at once.
     */
    TestServer visited() {
        visited = true;
        return this;
    }

    private void visit() throws IOException, InterruptedException {
        Bot first = new Bot("First", 1, bot -> { });
        try {
            first.connect("127.0.0.1", port);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
        for (int i = 0; i < 200 && !first.spawned && first.connected(); i++) {
            Thread.sleep(100);
        }
        Thread.sleep(1500);
        first.disconnect();
        Thread.sleep(500);
    }

    /** Runs a console command. */
    public synchronized void command(String cmd) throws IOException {
        stdin.write(dialect.apply(cmd));
        stdin.write('\n');
        stdin.flush();
    }

    /** Waits until a line of the server's output matches; returns its index. */
    public int waitFor(Pattern p, int seconds) throws IOException, InterruptedException {
        return waitFor(p, seconds, 0);
    }

    public int waitFor(Pattern p, int seconds, int fromLine) throws IOException, InterruptedException {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        int seen = fromLine;
        while (System.nanoTime() < end) {
            synchronized (output) {
                for (; seen < output.size(); seen++) {
                    if (p.matcher(output.get(seen)).find()) {
                        return seen;
                    }
                }
            }
            if (!process.isAlive()) {
                throw new IOException("server exited: " + tail(30));
            }
            Thread.sleep(50);
        }
        throw new IOException("timed out waiting for " + p + ": " + tail(30));
    }

    /** Waits until all of them are in the world, which takes a busy machine longer than a quiet one. */
    public void awaitJoined(Collection<ModernClient> clients) throws IOException, InterruptedException {
        for (ModernClient c : clients) {
            waitFor(Pattern.compile(Pattern.quote(c.name) + " joined the game"), 60);
        }
        Thread.sleep(2000L);
    }

    public int lines() {
        synchronized (output) {
            return output.size();
        }
    }

    public List<String> output(int from) {
        synchronized (output) {
            return new ArrayList<>(output.subList(Math.min(from, output.size()), output.size()));
        }
    }

    public String tail(int n) {
        synchronized (output) {
            return String.join("\n", output.subList(Math.max(0, output.size() - n), output.size()));
        }
    }

    /** A player whose connection is gone, with the last lines of the server's log that may say why. */
    public String lost(String name, String reason) {
        List<String> said = new ArrayList<>();
        for (String line : output(0)) {
            if (line.contains(name) ? line.contains("onnection") || line.contains("kick") || line.contains("WARN")
                    : line.contains("ERROR]") || line.contains("Exception")) {
                said.add(line.trim());
            }
        }
        return name + " lost its connection: " + reason + "; the server's log: "
                + String.join(" | ", said.subList(Math.max(0, said.size() - 6), said.size()));
    }

    public long pid() {
        try {
            return (Long) Process.class.getMethod("pid").invoke(process);
        } catch (ReflectiveOperationException e) {
            return -1L;
        }
    }

    public Path dataFolder() {
        return dir.resolve("plugins").resolve("Cryon");
    }

    @Override
    public void close() {
        if (proxy != null) {
            proxy.close();
        }
        if (process == null) {
            return;
        }
        try {
            if (process.isAlive()) {
                command("stop");
                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            }
        } catch (IOException | InterruptedException e) {
            process.destroyForcibly();
        }
        if (outputFile != null) {
            outputFile.close();
        }
    }

    public static Path path(String s) {
        return Paths.get(s);
    }
}
