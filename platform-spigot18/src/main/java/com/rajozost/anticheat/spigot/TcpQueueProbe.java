package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.util.Stamps;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * What stands between each player and this server ({@link NetRoute}), and so what the kernel's TCP data
 * ({@link SocketSampler}, Linux only) is about: the player's own machine, or a proxy that ends TCP and acknowledges for
 * the client, which would make lag behind it look like Blink In. A proxy is known by {@code bungeecord: true} in spigot.yml, by
 * a game address that differs from the socket's (IP forwarding), or by a socket the kernel has no row for (PROXY protocol
 * that changes the channel's address); {@link PeerGuard} finds those that do not forward. The lag checks need it on every
 * system: a packet lost behind a proxy costs the player's own part of the route ({@code latency.ProxyLeg}).
 * {@code kernel-tcp: off} in config.yml turns the reading off, not this. {@link NetCommand} shows it.
 */
final class TcpQueueProbe {

    /** Logged once per start when a player comes through a proxy that forwards the player's IP. */
    static final String FORWARD_WARNING = "A TCP proxy with IP forwarding stands in front of this server (classic"
            + " TCPShield, HAProxy/PROXY protocol, a host's DDoS proxy). It acknowledges TCP for the players, so"
            + " BacktrackH, BlinkG/H and PingSpoofC/D cannot judge them. %s A tunnel that does not end TCP (TCPShield Sentry"
            + " Tunnel) or a direct connection keeps all checks. /cryon net shows it per player; see docs/NETWORK.md.";
    private static final String OWN_PART = "The other lag checks judge the player's own part of the route.";
    private static final String WHOLE_ROUTE = "The other lag checks judge the whole route: the way to the proxy is only"
            + " measured on Linux with kernel-tcp: auto.";
    private static final long CLASSIFY_TICKS = 100L;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final boolean bungee;
    private SocketSampler sampler;
    private BukkitTask classifier;
    private final GuardFile guardFile;
    private PeerGuard guard;
    /** Server-wide: why the kernel's TCP data is read for nobody, or null. */
    private volatile String serverMode;
    /** Players behind a TCP proxy with IP forwarding at the last classification. */
    private volatile int forwarded;
    private boolean forwardWarned;

    TcpQueueProbe(JavaPlugin plugin, SessionRegistry sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.bungee = ClientVersions.behindProxy();
        this.guardFile = new GuardFile(plugin, "shared-addresses.txt");
    }

    void start() {
        serverMode = notMeasured();
        if (serverMode == null) {
            startSampler();
        }
        if (serverMode != null) {
            plugin.getLogger().info("BacktrackH, BlinkG/H and PingSpoofC/D do not judge: " + serverMode);
        }
        classifier = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::classify), 20L,
                CLASSIFY_TICKS);
    }

    /** Why the kernel's TCP data is not read on this server, or null. */
    private String notMeasured() {
        if ("off".equalsIgnoreCase(plugin.getConfig().getString("kernel-tcp", "auto").trim())) {
            return "kernel-tcp is off in config.yml";
        }
        if (!new File(TcpTable.FILES[0]).canRead()) {
            return "no " + TcpTable.FILES[0] + " (not Linux)";
        }
        return bungee ? "behind BungeeCord/Velocity, which acknowledges TCP for the players" : null;
    }

    private void startSampler() {
        try {
            sampler = SocketSampler.open(sessions, plugin.getLogger());
        } catch (IOException e) {
            serverMode = "cannot read " + TcpTable.FILES[0] + " (" + e + ")";
            return;
        }
        guard = guardFile.load();
        if (plugin.getConfig().getBoolean("local-network-test", false)) {
            guard.setTestLocal(true);
            plugin.getLogger().warning("BacktrackH, BlinkG/H, PingSpoofC/D: local-network-test is on: private addresses and"
                    + " proxies are judged as direct connections. Test servers only.");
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

    /** Main thread, every 5 s. */
    private void classify() {
        long now = System.nanoTime();
        // One list for both rounds: who joins in between is judged in the next pass, with everyone at that address.
        List<Session> online = new ArrayList<>(sessions.all());
        if (guard != null) {
            addAll(online);
        }
        int forwardedNow = 0;
        for (Session session : online) {
            NetRoute route = route(session, now);
            forwardedNow += route == NetRoute.FORWARDED || route == NetRoute.REWRITTEN ? 1 : 0;
            session.route(route);
            if (sampler == null) {
                tell(session, route);
            }
        }
        forwarded = forwardedNow;
        if (forwardedNow > 0 && !forwardWarned) {
            forwardWarned = true;
            plugin.getLogger().warning(String.format(FORWARD_WARNING, sampler == null ? WHOLE_ROUTE : OWN_PART));
        }
        if (guard != null) {
            guardFile.save(guard);
        }
    }

    /** Who is online from which address, before anyone is judged by it. */
    private void addAll(List<Session> online) {
        for (Session session : online) {
            InetAddress address = socketAddress(session);
            if (address != null) {
                guard.add(address, session.context().uuid());
            }
        }
    }

    private NetRoute route(Session session, long now) {
        InetAddress socket = socketAddress(session);
        Player player = Bukkit.getPlayer(session.context().uuid());
        InetSocketAddress game = player == null ? null : player.getAddress();
        PeerGuard.Verdict verdict = guard == null || socket == null ? null
                : guard.judge(socket, session.context().uuid(), now);
        PlayerSocket kernel = session.socket;
        return NetRoute.of(bungee, socket, game == null ? null : game.getAddress(), verdict,
                kernel != null && kernel.missing(), kernel != null && kernel.machine.shown());
    }

    /** Without a {@link SocketSampler} nothing else brings the route to the checks, and to a trace that starts later. */
    private static void tell(Session session, NetRoute route) {
        Executor loop = session.packets.eventLoop();
        if (loop == null) {
            return;
        }
        try {
            loop.execute(() -> {
                long now = System.nanoTime();
                session.sink().socketSample(now, now, route.peer, Stamps.NEVER, Long.MAX_VALUE, -1, -1);
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops).
        }
    }

    private static InetAddress socketAddress(Session session) {
        try {
            InetSocketAddress address = session.user().getAddress();
            return address == null ? null : address.getAddress();
        } catch (Throwable t) {
            return null;
        }
    }
}
