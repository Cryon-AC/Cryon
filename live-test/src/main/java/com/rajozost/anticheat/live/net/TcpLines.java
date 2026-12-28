package com.rajozost.anticheat.live.net;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Lines of real TCP connections (docs/LIVE-TEST.md, "Real TCP lines"): the server runs in a network namespace of its own,
 * and {@code tools/lines.c} carries the packets between the two, late, lost or held as each player's line does. The
 * server's kernel then knows of every player what it knows on the internet, which {@link LagProxy} takes away: it ends
 * the connection. Linux, a C compiler, and root or {@code sudo} without a password.
 */
public final class TcpLines implements Closeable {

    /** Where the bots connect to. Neither address is a private one: the plugin takes the bots for direct players. */
    public static final String SERVER = "198.19.0.1";
    private static final String NAMESPACE = "cryon-live";
    private static final String CLIENT_DEVICE = "cryon-c";
    private static final String SERVER_DEVICE = "cryon-s";

    private final boolean root;
    private final Process relay;

    /** One address for each of {@code lines} ({@link #address}), described as {@code tools/lines.c} reads it. */
    public TcpLines(Path dir, Path source, List<String> lines, long seed) throws IOException, InterruptedException {
        root = "root".equals(System.getProperty("user.name"));
        Files.createDirectories(dir);
        Path program = dir.resolve("lines");
        run(Arrays.asList("cc", "-O2", "-o", program.toString(), source.toString(), "-lm"));
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            rows.add(address(i).getHostAddress() + " " + lines.get(i));
        }
        Path file = dir.resolve("lines.txt");
        Files.write(file, rows, StandardCharsets.UTF_8);
        // What an earlier run left behind.
        tryIp("netns", "del", NAMESPACE);
        tryIp("route", "del", "local", "198.18.0.0/17", "dev", "lo");
        relay = new ProcessBuilder(asRoot(program.toString(), CLIENT_DEVICE, SERVER_DEVICE, file.toString(),
                Long.toString(seed))).redirectErrorStream(true).start();
        byte[] ready = new byte[6];
        int n = relay.getInputStream().read(ready);
        String said = new String(ready, 0, Math.max(0, n), StandardCharsets.UTF_8);
        if (!said.startsWith("ready")) {
            throw new IOException("lines did not start: " + said);
        }
        ip("netns", "add", NAMESPACE);
        ip("link", "set", SERVER_DEVICE, "netns", NAMESPACE);
        ip("addr", "add", "198.18.255.254/32", "dev", CLIENT_DEVICE);
        ip("link", "set", CLIENT_DEVICE, "up");
        ip("route", "add", SERVER + "/32", "dev", CLIENT_DEVICE);
        ip("route", "add", "local", "198.18.0.0/17", "dev", "lo"); // every bot's address is this machine's
        ip("-n", NAMESPACE, "link", "set", "lo", "up");
        ip("-n", NAMESPACE, "addr", "add", SERVER + "/32", "dev", SERVER_DEVICE);
        ip("-n", NAMESPACE, "link", "set", SERVER_DEVICE, "up");
        ip("-n", NAMESPACE, "route", "add", "198.18.0.0/16", "dev", SERVER_DEVICE);
    }

    /** The address of the {@code i}th line's player. */
    public static InetAddress address(int i) throws IOException {
        return InetAddress.getByAddress(new byte[] {(byte) 198, 18, (byte) (1 + i / 200), (byte) (1 + i % 200)});
    }

    /** What goes in front of a command that runs on the server's side, as this user. */
    public List<String> onServer() {
        List<String> command = new ArrayList<>(asRoot("ip", "netns", "exec", NAMESPACE));
        if (!root) {
            command.addAll(Arrays.asList("sudo", "-n", "-u", System.getProperty("user.name")));
        }
        return command;
    }

    private List<String> asRoot(String... command) {
        List<String> all = new ArrayList<>(root ? Collections.<String>emptyList() : Arrays.asList("sudo", "-n"));
        all.addAll(Arrays.asList(command));
        return all;
    }

    private void ip(String... args) throws IOException, InterruptedException {
        List<String> command = asRoot("ip");
        command.addAll(Arrays.asList(args));
        run(command);
    }

    private void tryIp(String... args) throws InterruptedException {
        try {
            ip(args);
        } catch (IOException nothingThere) {
            // the usual case
        }
    }

    private static void run(List<String> command) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        p.getOutputStream().close();
        StringBuilder said = new StringBuilder();
        int c;
        while ((c = p.getInputStream().read()) >= 0) {
            said.append((char) c);
        }
        if (p.waitFor() != 0) {
            throw new IOException(String.join(" ", command) + ": " + said);
        }
    }

    /** After the server has stopped. */
    @Override
    public void close() {
        try {
            relay.getOutputStream().close(); // it ends with its input
            relay.waitFor(5, TimeUnit.SECONDS);
            tryIp("netns", "del", NAMESPACE);
            tryIp("route", "del", "local", "198.18.0.0/17", "dev", "lo");
        } catch (IOException | InterruptedException e) {
            relay.destroyForcibly();
        }
    }
}
