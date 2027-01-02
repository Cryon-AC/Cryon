package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PingSpoofE's baseline: the server-list ping. The multiplayer menu opens a status connection, the server writes its
 * {@code S00} response and the 1.8.9 client answers with {@code C01} ping on its network thread the moment it has read
 * it ({@code ServerPinger}), outside the game connection that lag modules hold. Response written to ping read is one
 * round trip on the player's whole path, through any TCP proxy in front (TCPShield, a host's DDoS proxy): the proxy
 * cannot answer it for the client.
 *
 * <p>Samples are kept per address (the address the server sees, after TCPShield's forwarding: the connection's
 * {@code NetworkManager}), the smallest one in {@value StatusPingSamples#WINDOW_SECONDS} s. Each candidate keeps
 * its own measurement time. When a player joins from that address and
 * {@link PeerGuard} (on game addresses) says the address is the player's own (not private, not used by two accounts,
 * and two players were once online from their own addresses, so it is not a proxy without forwarding), the sample is
 * handed to the session ({@code statusPing}) and removed. Behind BungeeCord/Velocity the proxy answers status pings,
 * so nothing is measured here.
 *
 * <p>The ping at login is measured here too ({@link JoinPings}), for clients of every version. The answers are taken (and
 * dropped) by {@link InboundBridge} before anything else sees them. Not behind BungeeCord/Velocity: this probe is off
 * there, and the proxy, not the client, could answer.
 *
 * <p>Cost: one map entry per open status connection (at most {@value #MAX_OPEN}, gone after its ping) and per pinging
 * address with a bounded set of candidates. A 5-second task judges the online players' addresses.
 */
final class StatusPingProbe implements PacketListener, Listener {

    private static final long OPEN_NANOS = 30_000_000_000L;
    static final int MAX_OPEN = 1_024;
    /** A ping read this soon after the response was written came with the request. */
    private static final long TOGETHER_NANOS = 1_000_000L;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final boolean bungee;
    /** False on a modern server: {@link OldClients} asks for those of its 1.8 clients, the only ones judged on them. */
    private final boolean joinPingsHere;
    private final GuardFile guardFile;
    private PeerGuard guard;
    private BukkitTask classifier;
    private PacketListenerCommon listener;
    private volatile boolean addressBroken;
    private volatile Method socketAddress;

    private final JoinPings<User> joinPings = new JoinPings<>(this::writeJoinPing, this::handJoinPing);

    /** Status connections whose response was written, waiting for their ping: when it was written. */
    private final Map<User, Long> open = new ConcurrentHashMap<>();
    private final StatusPingSamples samples = new StatusPingSamples();

    StatusPingProbe(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.bungee = ClientVersions.behindProxy();
        this.joinPingsHere = sessions.engine().protocol() == Protocols.V1_8;
        this.guardFile = new GuardFile(plugin, "shared-game-addresses.txt");
    }

    void start() {
        if (bungee) {
            plugin.getLogger().info("PingSpoofE: the players come through a proxy, which answers the server list:"
                    + " not judged");
            return;
        }
        guard = guardFile.load();
        if (plugin.getConfig().getBoolean("local-network-test", false)) {
            guard.setTestLocal(true);
            plugin.getLogger().warning("PingSpoofE/PingSpoofF: local-network-test is on: private addresses are"
                    + " judged and no proof of direct connections is needed. Test servers only.");
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        listener = PacketEvents.getAPI().getEventManager().registerListener(this, PacketListenerPriority.MONITOR);
        classifier = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::classify), 100L, 100L);
    }

    void stop() {
        if (listener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(listener);
        }
        if (classifier != null) {
            classifier.cancel();
        }
        if (guard != null) {
            guardFile.saveNow(guard);
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (guard != null && event.getPacketType() == PacketType.Play.Server.JOIN_GAME) {
            User user = event.getUser();
            if (joinPingsHere) {
                event.getTasksAfterSend().add(() -> joined(user));
            }
            return;
        }
        if (guard == null || event.getPacketType() != PacketType.Status.Server.RESPONSE) {
            return;
        }
        long now = System.nanoTime();
        if (open.size() >= MAX_OPEN) {
            open.values().removeIf(at -> now - at > OPEN_NANOS);
            if (open.size() >= MAX_OPEN) {
                return;
            }
        }
        open.put(event.getUser(), now);
    }

    /** Event loop: the client plays, and is in no world yet or was put into it this moment. */
    void joined(User user) {
        if (guard != null && joinPings.size() < MAX_OPEN) {
            joinPings.begin(user, System.nanoTime());
        }
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        // Drop the login ping at once; otherwise the entry (and its channel) lingers until the 30 s expire, which a
        // flood of connections that log in and close can pile up.
        joinPings.gone(event.getUser());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (guard == null || event.getPacketType() != PacketType.Status.Client.PING) {
            return;
        }
        Long written = open.remove(event.getUser());
        if (written == null) {
            return;
        }
        long now = System.nanoTime();
        long rtt = now - written;
        InetAddress address = address(event.getUser());
        if (address == null || !roundTrip(rtt, guard.testLocal())
                || !guard.testLocal() && PeerGuard.reserved(address)) {
            return;
        }
        samples.record(address, rtt, now);
    }

    /**
     * False for a ping that did not wait for the response: vanilla's client does, but a launcher or a server-list tool on
     * the player's computer may write its request and its ping together. No player's own address is this near.
     */
    static boolean roundTrip(long rtt, boolean testLocal) {
        return rtt > 0 && (testLocal || rtt >= TOGETHER_NANOS);
    }

    /** Network thread, every keep-alive answer: true (and the answer is ours, to drop) if it answers a join ping. */
    boolean takeJoinPing(User user, long id, long now) {
        return joinPings.take(user, id, now);
    }

    private void writeJoinPing(User user, long id) {
        if (sessions.engine().plays(user)) {
            user.sendPacketSilently(new WrapperPlayServerKeepAlive(id));
        }
    }

    private void handJoinPing(User user, long roundTrip) {
        Session session = sessions.get(user);
        if (session != null) {
            ChannelHelper.runInEventLoop(user.getChannel(),
                    () -> session.sink().joinPing(System.nanoTime(), roundTrip));
        }
    }

    /** Main thread: hand the samples, if the player's address is the player's own, to the session. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        InetSocketAddress game = player.getAddress();
        Session session = sessions.get(player.getUniqueId());
        boolean statusOn = checks.rules().config().get(CheckType.PINGSPOOF_E).enabled;
        if (game == null || game.getAddress() == null || session == null) {
            return;
        }
        long now = System.nanoTime();
        StatusPingSamples.Sample sample = samples.take(game.getAddress(), now);
        PeerGuard.Verdict verdict = guard.judge(game.getAddress(), player.getUniqueId(), now);
        session.setStatusPath(verdict);
        if (verdict == PeerGuard.Verdict.OWN) {
            joinPings.own(session.user());
        }
        if (!statusOn || sample == null || verdict != PeerGuard.Verdict.OWN) {
            return;
        }
        long rtt = sample.rtt;
        long age = now - sample.measured;
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> session.sink().statusPing(now, rtt, age));
    }

    /** Main thread, every 5 s: the guard sees every online player, so two players online together confirm it. */
    private void classify() {
        long now = System.nanoTime();
        for (Player player : Bukkit.getOnlinePlayers()) {
            InetSocketAddress game = player.getAddress();
            if (game != null && game.getAddress() != null) {
                guard.judge(game.getAddress(), player.getUniqueId(), now);
            }
        }
        joinPings.expire(now);
        samples.expire(now);
        guardFile.save(guard);
    }


    /**
     * The address the server sees for this connection: the vanilla {@code NetworkManager}'s, which TCPShield's plugin
     * and BungeeCord forwarding rewrite, else the socket's.
     */
    private InetAddress address(User user) {
        Object channel = user.getChannel();
        SocketAddress address = null;
        if (!addressBroken) {
            try {
                Object manager = ChannelHelper.getPipelineHandler(channel, "packet_handler");
                if (manager != null) {
                    Method m = socketAddress;
                    if (m == null) {
                        m = find(manager.getClass());
                        socketAddress = m;
                    }
                    if (m != null) {
                        address = (SocketAddress) m.invoke(manager);
                    }
                }
            } catch (Throwable t) {
                addressBroken = true;
                plugin.getLogger().warning("PingSpoofE: cannot read the connection's address (" + t
                        + "), using the socket's");
            }
        }
        if (address == null) {
            address = ChannelHelper.remoteAddress(channel);
        }
        return address instanceof InetSocketAddress ? ((InetSocketAddress) address).getAddress() : null;
    }

    /** {@code getSocketAddress()}, else another getter of a SocketAddress that is not Paper's raw (socket) one. */
    private static Method find(Class<?> type) {
        Method other = null;
        for (Method m : type.getMethods()) {
            if (m.getParameterCount() != 0 || m.getReturnType() != SocketAddress.class
                    || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getName().equals("getSocketAddress")) {
                return m;
            }
            if (other == null && !m.getName().toLowerCase(java.util.Locale.ROOT).contains("raw")) {
                other = m;
            }
        }
        return other;
    }

    /** {@code /ac net}: whether this server measures the server-list ping, and the addresses remembered as shared. */
    String describe() {
        if (bungee) {
            return "behind BungeeCord/Velocity: the proxy answers the server list, not measured";
        }
        PeerGuard g = guard;
        if (g == null) {
            return "not started";
        }
        if (g.testLocal()) {
            return "measured (local-network-test: true, test server only)";
        }
        return g.confirmed() ? "measured (direct connections are proven)"
                : "waiting for proof (two players online from different IPs)";
    }
}
