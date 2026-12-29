package com.rajozost.anticheat.live;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Velocity in front of a modern {@link TestServer}, with the ViaVersion plugins that would else run on that. */
final class VelocityProxy implements AutoCloseable {

    /** Velocity 4.4.1, build 1. */
    private static final String SHA256 = "b42e65870c967e066c4ec464fcebfa115658facb676e0cce6077116b094e0b78";
    private static final String FILE = "velocity-4.4.1-1.jar";
    private static final String URL = "https://fill-data.papermc.io/v1/objects/" + SHA256 + "/" + FILE;
    /** What the two know each other by; both are gone with the test. */
    private static final String SECRET = "live-test";
    private static final int START_SECONDS = 60;

    final int port;
    private final Path dir;
    private final Path java;
    private final Path jar;
    private final int serverPort;
    private Process process;

    VelocityProxy(Path dir, Path cache, Path java, int port, int serverPort) throws IOException {
        this.dir = dir;
        this.java = java;
        this.jar = TestServer.download(URL, SHA256, cache.resolve(FILE)).toAbsolutePath();
        this.port = port;
        this.serverPort = serverPort;
    }

    /** What the server's {@code config/paper-global.yml} says of it. */
    static String paperConfig() {
        return "proxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '" + SECRET + "'\n";
    }

    /** Once the server runs: ViaVersion asks it for its release. */
    void start(List<Path> plugins) throws IOException, InterruptedException {
        Files.createDirectories(dir.resolve("plugins"));
        for (Path plugin : plugins) {
            Files.copy(plugin, dir.resolve("plugins").resolve(plugin.getFileName()));
        }
        Files.createDirectories(dir.resolve("plugins").resolve("bStats"));
        write("plugins/bStats/config.txt", "enabled=false\n");
        write("forwarding.secret", SECRET);
        write("velocity.toml", String.join("\n",
                "config-version = \"2.7\"",
                "bind = \"127.0.0.1:" + port + "\"",
                "online-mode = false",
                "force-key-authentication = false",
                "player-info-forwarding-mode = \"modern\"",
                "forwarding-secret-file = \"forwarding.secret\"",
                "[servers]",
                "live = \"127.0.0.1:" + serverPort + "\"",
                "try = [\"live\"]",
                "[forced-hosts]",
                "[advanced]",
                "login-ratelimit = 0", ""));
        Path log = dir.resolve("console.log");
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-Xmx512M", "-jar", jar.toString())
                .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().remove("_JAVA_OPTIONS");
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        process = builder.start();
        long end = System.nanoTime() + START_SECONDS * 1_000_000_000L;
        // ViaVersion takes the server for its oldest release until it has asked, and then writes the answer down.
        Path asked = dir.resolve("plugins").resolve("viaversion").resolve("config.yml");
        while (!says(log, "Done (") || !says(asked, "\n  live: ")) {
            if (!process.isAlive() || System.nanoTime() > end) {
                throw new IOException("Velocity did not start, see " + log);
            }
            Thread.sleep(100L);
        }
    }

    private static boolean says(Path file, String text) throws IOException {
        return Files.exists(file) && new String(Files.readAllBytes(file), StandardCharsets.UTF_8).contains(text);
    }

    private void write(String file, String text) throws IOException {
        Files.write(dir.resolve(file), text.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        if (process == null) {
            return;
        }
        process.destroy();
        try {
            if (!process.waitFor(10L, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
        }
    }
}
