package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * Which players' sockets the kernel's TCP data ({@link SocketSampler}, Linux only) says something about the player for:
 * those connected directly. Not with {@code bungeecord: true} in spigot.yml, not from a loopback address, not when the
 * game address differs from the socket's (IP forwarding by a proxy), and not when {@link PeerGuard} says the peer is not
 * the player's own (a private address, or an IP seen with two accounts now or before: a proxy without forwarding). A
 * proxy acknowledges for the client, which would make lag behind it look like Blink In. {@code kernel-tcp: off} in
 * config.yml turns all of it off. {@link #describe} tells {@code /ac net} why.
 */
final class TcpQueueProbe {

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
            + " /cryon net shows it per player; see docs/NETWORK.md.";
    private static final long CLASSIFY_NANOS = 5_000_000_000L;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final boolean bungee;
    private SocketSampler sampler;
    private BukkitTask classifier;
    private final GuardFile guardFile;
    private PeerGuard guard;
    /** Server-wide: why nobody is judged by kernel data, or null when sockets are classified per player. */
    private volatile String serverMode;
    /** Players online at the last classification whose socket is a TCP proxy's (IP forwarding). */
    private volatile int forwarded;
    private boolean forwardWarned;

    TcpQueueProbe(JavaPlugin plugin, SessionRegistry sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.bungee = GuardFile.behindBungee();
        this.guardFile = new GuardFile(plugin, "shared-addresses.txt");
    }

    void start() {
        if ("off".equalsIgnoreCase(plugin.getConfig().getString("kernel-tcp", "auto").trim())) {
            serverMode = "disabled (kernel-tcp: off in config.yml)";
            plugin.getLogger().info("BlinkG/PingSpoofC/PingSpoofD: kernel-tcp is off in config.yml, not judged");
            return;
        }
        if (!new File(TcpTable.FILES[0]).canRead()) {
            serverMode = "no " + TcpTable.FILES[0] + " (not Linux)";
            plugin.getLogger().info("BlinkG: no " + TcpTable.FILES[0] + " (not Linux), Blink In is not judged");
            return;
        }
        if (bungee) {
            serverMode = "behind BungeeCord/Velocity: not measured";
            plugin.getLogger().info("BlinkG: bungeecord is on in spigot.yml: the proxy acknowledges TCP for the players,"
                    + " so Blink In is not judged.");
            return;
        }
        guard = guardFile.load();
        if (plugin.getConfig().getBoolean("local-network-test", false)) {
            guard.setTestLocal(true);
            plugin.getLogger().warning("BlinkG/PingSpoofC/PingSpoofD: local-network-test is on: private addresses and"
                    + " proxies are judged as direct connections. Test servers only.");
        }
        classifier = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::classify), 20L, CLASSIFY_NANOS / 50_000_000L);
        try {
            sampler = SocketSampler.open(sessions, plugin.getLogger());
        } catch (IOException e) {
            serverMode = "cannot read " + TcpTable.FILES[0] + " (" + e + ")";
            plugin.getLogger().warning("BlinkG, PingSpoofC and PingSpoofD: " + serverMode + ", not judged");
            return;
        }
        sessions.onCreate(PlayerSocket::install);
        sampler.start();
    }

    void stop() {
        if (sampler != null) {
            sampler.stop();
        }
        if (classifier != null) {
            classifier.cancel();
        }
        for (Session session : sessions.all()) {
            PlayerSocket.remove(session);
        }
        if (guard != null) {
            guardFile.saveNow(guard);
        }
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

    /** Main thread: decides per session whether its socket is the client's own ({@link PlayerSocket#peer}). */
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
            int peer = ConnectionEvents.PEER_UNKNOWN;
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
                    peer = ConnectionEvents.PEER_PLAYER;
                    path = PeerGuard.Verdict.OWN.text + ": the kernel is measured from " + TcpTable.FILES[0];
                }
            }
            PlayerSocket socket = session.socket;
            if (socket != null) {
                socket.peer(peer);
            }
            session.setNetPath(path);
        }
        forwarded = forwardedNow;
        if (forwardedNow > 0 && !forwardWarned) {
            forwardWarned = true;
            plugin.getLogger().warning(FORWARD_WARNING);
        }
        guardFile.save(guard);
    }

    private static InetSocketAddress socketAddress(Session session) {
        try {
            return session.user().getAddress();
        } catch (Throwable t) {
            return null;
        }
    }
}
