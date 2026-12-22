package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.latency.KernelRto;
import com.rajozost.anticheat.proxyprobe.PeerGuard;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Locale;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * BlinkG's proof (Linux only): reads the kernel's TCP table ({@code /proc/net/tcp} and {@code tcp6}) while a player
 * has an own transaction unanswered for {@value #PENDING_MS} ms or more, and tells {@link LagChecks#kernelAcked} when
 * that player's socket has nothing left in its send queue (every byte the server wrote was acknowledged by the
 * client's kernel). A real downlink outage keeps the queue full; a client that holds what it received (Blink In)
 * has acknowledged it.
 *
 * <p>Only for players connected directly: not with {@code bungeecord: true} in spigot.yml (there
 * {@link ProxyQueueProbe} asks the proxy instead, when {@code blinkg-proxy.secret} is set), not from a loopback
 * address, not when the game address differs from the socket's (IP forwarding by a proxy), and not when
 * {@link PeerGuard} says the peer is not the player's own (a private address, or an IP seen with two accounts now or
 * before: a proxy without forwarding). A proxy acknowledges for the client, which would make lag behind it look like
 * Blink In. {@code kernel-tcp: off} in config.yml turns all of it off. {@link #describe} tells {@code /ac net} why.
 *
 * <p>Async every 100 ms. Reads the table only while some player qualifies; allocation per read is the lines read.
 *
 * <p>PingSpoofC without a proxy: once a second the same table's RTO column of every such player's socket gives an
 * upper bound of the kernel's round trip to the client ({@link KernelRto}), passed to
 * {@link PingSpoofChecks#kernelRtt}. Behind BungeeCord the proxy answers instead ({@link ProxyQueueProbe}).
 */
final class TcpQueueProbe {

    static final int PENDING_MS = 400;
    static final String FORWARDED_PATH = "IP forwarding (TCPShield/HAProxy in front): not measured";
    /**
     * Logged once per start when a player's socket belongs to a proxy that forwards the player's IP. Such a proxy
     * terminates TCP and acknowledges for the client, so nothing on this server can see the client's own TCP.
     */
    static final String FORWARD_WARNING = "A TCP proxy with IP forwarding stands in front of this server (classic"
            + " TCPShield, HAProxy/PROXY protocol, a host's DDoS proxy). It acknowledges TCP for the players, so"
            + " BlinkG, PingSpoofC and PingSpoofD cannot judge them, and PingSpoofE only sees server list pings the"
            + " proxy passes on (TCPShield answers them from its cache). All other lag checks still run. A tunnel"
            + " that does not terminate TCP (TCPShield Sentry Tunnel) or a direct connection keeps all of them."
            + " /ac net shows it per player; see docs/NETWORK.md.";
    private static final long CLASSIFY_NANOS = 5_000_000_000L;
    private static final String[] TABLES = {"/proc/net/tcp", "/proc/net/tcp6"};

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final boolean bungee;
    private ProxyQueueProbe proxy;
    private BukkitTask sampler;
    private BukkitTask classifier;
    private BukkitTask rttSampler;
    private volatile boolean broken;
    private volatile boolean rttBroken;
    private long rtoMinNanos = KernelRto.DEFAULT_RTO_MIN_NANOS;
    private final File guardFile;
    private PeerGuard guard;
    /** Guards {@link #guardWritten}; held for the whole write of the guard file. */
    private final Object guardWrite = new Object();
    /** Main thread: number of the newest snapshot of the guard handed to {@link #writeGuard}. */
    private long guardQueued;
    /** Under {@link #guardWrite}: number of the snapshot on disk. */
    private long guardWritten;
    /** Server-wide: why nobody is judged by kernel data, or null when sockets are classified per player. */
    private volatile String serverMode;
    /** Players online at the last classification whose socket is a TCP proxy's (IP forwarding). */
    private volatile int forwarded;
    private boolean forwardWarned;

    TcpQueueProbe(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        boolean b;
        try {
            b = YamlConfiguration.loadConfiguration(new File("spigot.yml")).getBoolean("settings.bungeecord", false);
        } catch (RuntimeException e) {
            b = false;
        }
        this.bungee = b;
        this.guardFile = new File(plugin.getDataFolder(), "shared-addresses.txt");
    }

    void start() {
        if ("off".equalsIgnoreCase(plugin.getConfig().getString("kernel-tcp", "auto").trim())) {
            serverMode = "disabled (kernel-tcp: off in config.yml)";
            plugin.getLogger().info("BlinkG/PingSpoofC/PingSpoofD: kernel-tcp is off in config.yml, not judged");
            return;
        }
        if (!new File(TABLES[0]).canRead()) {
            serverMode = "no " + TABLES[0] + " (not Linux)";
            plugin.getLogger().info("BlinkG: no " + TABLES[0] + " (not Linux), Blink In is not judged");
            return;
        }
        if (bungee) {
            String secret = plugin.getConfig().getString("blinkg-proxy.secret", "");
            if (ProbeProtocol.validSecret(secret)) {
                serverMode = "behind BungeeCord/Velocity: Cryon-Proxy measures";
                proxy = new ProxyQueueProbe(plugin, sessions, checks, secret.trim());
                proxy.start();
            } else {
                serverMode = "behind BungeeCord/Velocity without blinkg-proxy.secret: not measured";
                plugin.getLogger().info("BlinkG: bungeecord is on in spigot.yml and blinkg-proxy.secret is not set:"
                        + " Blink In is not judged. Install Cryon-Proxy on the proxy and copy its secret here.");
            }
            return;
        }
        List<String> saved = null;
        try {
            if (guardFile.isFile()) {
                saved = Files.readAllLines(guardFile.toPath(), StandardCharsets.US_ASCII);
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("Cannot read " + guardFile + " (" + e + "), starting without it");
        }
        guard = new PeerGuard(saved);
        if (plugin.getConfig().getBoolean("local-network-test", false)) {
            guard.setTestLocal(true);
            plugin.getLogger().warning("BlinkG/PingSpoofC/PingSpoofD: local-network-test is on: private addresses and"
                    + " proxies are judged as direct connections. Test servers only.");
        }
        classifier = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::classify), 20L, CLASSIFY_NANOS / 50_000_000L);
        sampler = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::sample, 2L, 2L);
        try {
            rtoMinNanos = KernelRto.rtoMinNanos(new String(Files.readAllBytes(
                    Paths.get("/proc/sys/net/ipv4/tcp_rto_min_us")), StandardCharsets.US_ASCII));
        } catch (IOException | RuntimeException e) {
            rtoMinNanos = KernelRto.DEFAULT_RTO_MIN_NANOS; // before Linux 6.11: the built-in 200 ms
        }
        plugin.getLogger().info(String.format(Locale.ROOT, "PingSpoofC: reading the clients' TCP round trip from %s (RTO minus"
                + " %.0f ms)", TABLES[0], rtoMinNanos / 1e6));
        rttSampler = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::sampleRtt, 20L, 20L);
    }

    /** The proxy probe, or null when this server does not ask a proxy. */
    ProxyQueueProbe proxy() {
        return proxy;
    }

    void stop() {
        if (proxy != null) {
            proxy.stop();
        }
        if (sampler != null) {
            sampler.cancel();
        }
        if (classifier != null) {
            classifier.cancel();
        }
        if (rttSampler != null) {
            rttSampler.cancel();
        }
        saveGuard();
    }

    /** {@code /ac net}: whether this player's kernel TCP data is read, and why not. */
    String describe(Session session) {
        String mode = serverMode;
        if (mode != null) {
            return mode;
        }
        String path = session.netPath();
        return path == null ? "not assessed yet (happens every 5 seconds)" : path;
    }

    /** {@code /ac net}: the server-wide mode, or null when players are classified one by one. */
    String serverMode() {
        return serverMode;
    }

    /** Players behind a TCP proxy with IP forwarding at the last classification (every 5 s). */
    int forwarded() {
        return forwarded;
    }

    /** Addresses remembered as shared, or -1 when not classified here. */
    int sharedAddresses() {
        PeerGuard g = guard;
        return g == null ? -1 : g.sharedCount();
    }

    /** Main thread, on stop: writes what changed since the last snapshot or was queued and not yet written. */
    private void saveGuard() {
        PeerGuard g = guard;
        if (g == null) {
            return;
        }
        boolean dirty = g.takeDirty();
        synchronized (guardWrite) {
            if (!dirty && guardWritten >= guardQueued) {
                return;
            }
        }
        writeGuard(g.save(), ++guardQueued);
    }

    /**
     * Any thread: writes one snapshot through a temp file and an atomic rename, one write at a time. A snapshot older
     * than the one on disk is dropped, so a slow write never replaces newer data, and a crash leaves the old file.
     */
    private void writeGuard(List<String> lines, long snapshot) {
        synchronized (guardWrite) {
            if (snapshot <= guardWritten) {
                return;
            }
            File tmp = new File(guardFile.getParentFile(), guardFile.getName() + ".tmp");
            try {
                Files.createDirectories(guardFile.getParentFile().toPath());
                Files.write(tmp.toPath(), lines, StandardCharsets.US_ASCII);
                Files.move(tmp.toPath(), guardFile.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                guardWritten = snapshot;
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warning("Cannot write " + guardFile + " (" + e + ")");
            }
        }
    }

    /**
     * Async, once a second: PingSpoofC's kernel round trip of every directly connected player, an upper bound from
     * the RTO column. One read of the table while some player qualifies.
     */
    private void sampleRtt() {
        if (rttBroken || !checks.config().get(CheckType.PINGSPOOF_C).enabled) {
            return;
        }
        Map<String, Session> wanted = null;
        for (Session session : sessions.all()) {
            String[] keys = session.tcpKeys();
            if (keys == null || session.check(PingSpoofChecks.class) == null) {
                continue;
            }
            if (wanted == null) {
                wanted = new HashMap<>();
            }
            for (String key : keys) {
                wanted.put(key, session);
            }
        }
        if (wanted == null) {
            return;
        }
        long sampled = System.nanoTime();
        for (String table : TABLES) {
            try (BufferedReader in = new BufferedReader(new FileReader(table))) {
                in.readLine();
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.trim().split("\\s+");
                    if (f.length < 5 || !"01".equals(f[3])) {
                        continue;
                    }
                    Session session = wanted.get(f[2]);
                    if (session == null) {
                        continue;
                    }
                    long ticks = KernelRto.rtoTicks(f);
                    if (ticks < 0) {
                        continue;
                    }
                    long upper = KernelRto.srttUpperNanos(ticks, rtoMinNanos);
                    if (upper == KernelRto.LOWER_MIN) {
                        rttBroken = true;
                        plugin.getLogger().warning("PingSpoofC: a client socket has an RTO below "
                                + rtoMinNanos / 1_000_000L + " ms (an rto_min route option?): the round trip cannot"
                                + " be bounded, PingSpoofC is not judged until restart");
                        return;
                    }
                    PingSpoofChecks pingSpoof = session.check(PingSpoofChecks.class);
                    if (pingSpoof != null) {
                        ChannelHelper.runInEventLoop(session.user().getChannel(),
                                () -> pingSpoof.kernelRtt(session.context(), sampled, upper, 0L));
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (table.equals(TABLES[0])) {
                    rttBroken = true;
                    plugin.getLogger().warning("PingSpoofC: cannot read " + table + " (" + e + "), not judged");
                    return;
                }
            }
        }
    }

    /** Main thread: decides per session whether its socket is the client's own, and the keys of its table rows. */
    private void classify() {
        long now = System.nanoTime();
        Map<InetAddress, Integer> sharedNow = new HashMap<>();
        for (Session session : sessions.all()) {
            InetSocketAddress raw = socketAddress(session);
            if (raw != null && raw.getAddress() != null) {
                sharedNow.merge(raw.getAddress(), 1, Integer::sum);
            }
        }
        int forwardedNow = 0;
        for (Session session : sessions.all()) {
            InetSocketAddress raw = socketAddress(session);
            String[] keys = null;
            String path;
            if (raw == null || raw.getAddress() == null) {
                path = "unknown socket address: not measured";
            } else {
                Player player = Bukkit.getPlayer(session.context().uuid());
                InetSocketAddress game = player == null ? null : player.getAddress();
                if (sharedNow.get(raw.getAddress()) > 1) {
                    guard.markShared(raw.getAddress());
                }
                PeerGuard.Verdict verdict = guard.judge(raw.getAddress(), session.context().uuid(), now);
                if (game == null || !raw.getAddress().equals(game.getAddress())) {
                    path = FORWARDED_PATH;
                    if (game != null) {
                        forwardedNow++;
                    }
                } else if (verdict != PeerGuard.Verdict.OWN) {
                    path = verdict.text + ": not measured";
                } else {
                    keys = keys(raw);
                    path = PeerGuard.Verdict.OWN.text + ": the kernel is measured from " + TABLES[0];
                }
            }
            session.setTcpKeys(keys);
            session.setNetPath(path);
        }
        forwarded = forwardedNow;
        if (forwardedNow > 0 && !forwardWarned) {
            forwardWarned = true;
            plugin.getLogger().warning(FORWARD_WARNING);
        }
        if (guard.takeDirty()) {
            List<String> lines = guard.save();
            long snapshot = ++guardQueued;
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> writeGuard(lines, snapshot));
        }
    }

    private static InetSocketAddress socketAddress(Session session) {
        try {
            return session.user().getAddress();
        } catch (Throwable t) {
            return null;
        }
    }

    /** The rem_address column for this address: IPv4, IPv4-mapped IPv6 (dual-stack listener), or IPv6. */
    static String[] keys(InetSocketAddress address) {
        byte[] b = address.getAddress().getAddress();
        String port = String.format(Locale.ROOT, ":%04X", address.getPort());
        if (address.getAddress() instanceof Inet4Address) {
            String word = word(b, 0);
            return new String[]{word + port, "0000000000000000FFFF0000" + word + port};
        }
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i += 4) {
            sb.append(word(b, i));
        }
        return new String[]{sb + port};
    }

    /** One 32-bit word as the kernel prints it: host order, little-endian on x86/ARM. */
    private static String word(byte[] b, int at) {
        return String.format(Locale.ROOT, "%02X%02X%02X%02X", b[at + 3] & 0xFF, b[at + 2] & 0xFF, b[at + 1] & 0xFF, b[at] & 0xFF);
    }

    /**
     * Async: reads the table while some directly connected player has a transaction pending long enough (BlinkG:
     * {@value #PENDING_MS} ms, PingSpoofD: {@link PingSpoofChecks#D_PENDING_MS} ms).
     */
    private void sample() {
        boolean blink = checks.config().get(CheckType.BLINK_G).enabled;
        boolean hold = checks.config().get(CheckType.PINGSPOOF_D).enabled;
        if (broken || (!blink && !hold)) {
            return;
        }
        long now = System.nanoTime();
        long min = (hold ? PingSpoofChecks.D_PENDING_MS : PENDING_MS) * 1_000_000L;
        Map<String, Session> wanted = null;
        for (Session session : sessions.all()) {
            String[] keys = session.tcpKeys();
            if (keys == null || (session.check(LagChecks.class) == null && session.check(PingSpoofChecks.class) == null)
                    || session.context().latency().oldestPendingAgeNanos(now) < min) {
                continue;
            }
            if (wanted == null) {
                wanted = new HashMap<>();
            }
            for (String key : keys) {
                wanted.put(key, session);
            }
        }
        if (wanted == null) {
            return;
        }
        long sampled = System.nanoTime();
        for (String table : TABLES) {
            try (BufferedReader in = new BufferedReader(new FileReader(table))) {
                in.readLine();
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.trim().split("\\s+", 6);
                    if (f.length < 5 || !"01".equals(f[3]) || !f[4].startsWith("00000000:")) {
                        continue;
                    }
                    Session session = wanted.get(f[2]);
                    if (session != null) {
                        LagChecks lag = blink ? session.check(LagChecks.class) : null;
                        PingSpoofChecks pingSpoof = hold ? session.check(PingSpoofChecks.class) : null;
                        // PingSpoofD: the queue was empty when read, which is now (later than sampled).
                        long read = System.nanoTime();
                        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
                            if (lag != null) {
                                lag.kernelAcked(session.context(), sampled);
                            }
                            if (pingSpoof != null) {
                                pingSpoof.kernelAcked(session.context(), read, read);
                            }
                        });
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (table.equals(TABLES[0])) {
                    broken = true;
                    plugin.getLogger().warning("BlinkG: cannot read " + table + " (" + e + "), Blink In is not judged");
                }
            }
        }
    }
}
