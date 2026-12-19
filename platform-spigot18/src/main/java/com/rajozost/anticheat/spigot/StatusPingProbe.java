package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.proxyprobe.PeerGuard;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PingSpoofE's baseline: the server-list ping. The multiplayer menu opens a status connection, the server writes its
 * {@code S00} response and the 1.8.9 client answers with {@code C01} ping on its network thread the moment it has read
 * it ({@code ServerPinger}), outside the game connection that lag modules hold. Response written to ping read is one
 * round trip on the player's whole path, through any TCP proxy in front (TCPShield, a host's DDoS proxy): the proxy
 * cannot answer it for the client.
 *
 * <p>Samples are kept per address (the address the server sees, after TCPShield's forwarding: the connection's
 * {@code NetworkManager}), the smallest one in {@value #WINDOW_SECONDS} s (queues only add to a round trip, and
 * parallel status pings that queue behind each other cannot raise it). When a player joins from that address and
 * {@link PeerGuard} (on game addresses) says the address is the player's own (not private, not used by two accounts,
 * and two players were once online from their own addresses, so it is not a proxy without forwarding), the sample is
 * handed to the session ({@code statusPing}) and removed. Behind BungeeCord/Velocity the proxy answers status pings,
 * so nothing is measured here.
 *
 * <p>PingSpoofF's baseline, the join ping, is measured here too: right after {@code JoinGame} is written, one keep-alive
 * with an own id. The 1.8.9 client answers keep-alives on its network thread ({@code handleKeepAlive} is not passed to
 * the main thread) and has not handled {@code JoinGame} yet, so it has no world or player, and lag modules that act
 * only in a world pass it. Written to answered is one round trip on the game connection's own path, which only queues
 * can make larger. The answer is taken (and dropped) by {@link InboundBridge} before anything else sees it, and handed
 * to the session once {@link PeerGuard} has called the address the player's own. Only native 1.8.9 clients; not behind
 * BungeeCord/Velocity (this probe is off there, and the proxy, not the client, could answer).
 *
 * <p>Cost: one map entry per open status connection (at most {@value #MAX_OPEN}, gone after its ping) and per pinging
 * address (at most {@value #MAX_SAMPLES}); a 5-second task judges the online players' addresses.
 */
final class StatusPingProbe implements PacketListener, Listener {

    static final int WINDOW_SECONDS = 120;
    private static final long WINDOW_NANOS = WINDOW_SECONDS * 1_000_000_000L;
    private static final long OPEN_NANOS = 30_000_000_000L;
    static final int MAX_OPEN = 1_024;
    static final int MAX_SAMPLES = 4_096;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final boolean bungee;
    private final File guardFile;
    private PeerGuard guard;
    private BukkitTask classifier;
    private volatile boolean addressBroken;
    private volatile Method socketAddress;

    /** PingSpoofF: join keep-alive ids, kept apart from the server's (positive) and the sessions' probes. */
    static final long JOIN_ID_BASE = -2_000_000_000L;
    private static final long JOIN_KEEP_NANOS = 30_000_000_000L;
    private final AtomicInteger joinCounter = new AtomicInteger();
    /** PingSpoofF: join keep-alives written, waiting for their answer: {id, written}. */
    private final Map<User, long[]> joinOpen = new ConcurrentHashMap<>();
    /** PingSpoofF: answered join pings not handed to a session yet: {round trip, answered}. */
    private final Map<User, long[]> joinDone = new ConcurrentHashMap<>();
    /** PingSpoofF: players whose address was judged their own at the join, waiting for the answer: when. */
    private final Map<User, Long> joinOwn = new ConcurrentHashMap<>();

    /** Status connections whose response was written, waiting for their ping: when it was written. */
    private final Map<User, Long> open = new ConcurrentHashMap<>();
    /** Per address: {smallest round trip, last measured}, within the window. Guarded by itself. */
    private final LinkedHashMap<InetAddress, long[]> samples = new LinkedHashMap<InetAddress, long[]>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<InetAddress, long[]> eldest) {
            return size() > MAX_SAMPLES;
        }
    };

    StatusPingProbe(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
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
        this.guardFile = new File(plugin.getDataFolder(), "shared-game-addresses.txt");
    }

    /** False behind BungeeCord/Velocity: the proxy answers the server list, not this server. */
    boolean active() {
        return guard != null;
    }

    void start() {
        if (bungee) {
            plugin.getLogger().info("PingSpoofE: bungeecord is on in spigot.yml, the proxy answers the server list:"
                    + " not judged");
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
            plugin.getLogger().warning("PingSpoofE/PingSpoofF: local-network-test is on: private addresses are"
                    + " judged and no proof of direct connections is needed. Test servers only.");
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        classifier = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::classify), 100L, 100L);
    }

    void stop() {
        if (classifier != null) {
            classifier.cancel();
        }
        save(false);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (guard != null && event.getPacketType() == PacketType.Play.Server.JOIN_GAME) {
            User user = event.getUser();
            ClientVersion version = user.getClientVersion();
            if (version != null && version.getProtocolVersion() == ClientVersion.V_1_8.getProtocolVersion()
                    && checks.config().get(CheckType.PINGSPOOF_F).enabled && joinOpen.size() < MAX_OPEN) {
                event.getTasksAfterSend().add(() -> writeJoinPing(user));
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
        if (address == null || rtt <= 0 || !guard.testLocal() && PeerGuard.reserved(address)) {
            return;
        }
        synchronized (samples) {
            long[] s = samples.get(address);
            if (s == null || now - s[1] > WINDOW_NANOS) {
                samples.put(address, new long[]{rtt, now});
            } else {
                s[0] = Math.min(s[0], rtt);
                s[1] = now;
            }
        }
    }

    /** Network thread, right after {@code JoinGame} was written: the join keep-alive. */
    private void writeJoinPing(User user) {
        long id = JOIN_ID_BASE - (joinCounter.getAndIncrement() & 0xFFFFF);
        joinOpen.put(user, new long[]{id, System.nanoTime()});
        user.sendPacketSilently(new WrapperPlayServerKeepAlive(id));
    }

    /**
     * Network thread, every keep-alive answer: true (and the answer is ours, to drop) if it answers this connection's
     * join keep-alive. Then the round trip goes to the session if the join already judged the address its own.
     */
    boolean takeJoinPing(User user, long id, long now) {
        long[] open = joinOpen.get(user);
        if (open == null || open[0] != id) {
            return false;
        }
        joinOpen.remove(user);
        long rtt = now - open[1];
        if (rtt > 0) {
            joinDone.put(user, new long[]{rtt, now});
            if (joinOwn.remove(user) != null) {
                handJoinPing(user);
            }
        }
        return true;
    }

    /** Either thread: whoever comes second (answer or join verdict) hands the join ping over, once. */
    private void handJoinPing(User user) {
        long[] done = joinDone.remove(user);
        Session session = sessions.get(user);
        if (done == null || session == null) {
            return;
        }
        long rtt = done[0];
        ChannelHelper.runInEventLoop(user.getChannel(), () -> session.sink().joinPing(System.nanoTime(), rtt));
    }

    /** Main thread: hand the samples, if the player's address is the player's own, to the session. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        InetSocketAddress game = player.getAddress();
        Session session = sessions.get(player.getUniqueId());
        boolean statusOn = checks.config().get(CheckType.PINGSPOOF_E).enabled;
        boolean joinOn = checks.config().get(CheckType.PINGSPOOF_F).enabled;
        if (game == null || game.getAddress() == null || session == null || !statusOn && !joinOn) {
            return;
        }
        long now = System.nanoTime();
        long[] sample;
        synchronized (samples) {
            sample = samples.remove(game.getAddress());
        }
        PeerGuard.Verdict verdict = guard.judge(game.getAddress(), player.getUniqueId(), now);
        session.setStatusPath(verdict);
        if (joinOn && verdict == PeerGuard.Verdict.OWN) {
            User user = session.user();
            joinOwn.put(user, now);
            if (joinDone.containsKey(user) && joinOwn.remove(user) != null) {
                handJoinPing(user);
            }
        }
        if (!statusOn || sample == null || now - sample[1] > WINDOW_NANOS || verdict != PeerGuard.Verdict.OWN) {
            return;
        }
        long rtt = sample[0];
        long age = now - sample[1];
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
        joinOpen.values().removeIf(o -> now - o[1] > JOIN_KEEP_NANOS);
        joinDone.values().removeIf(d -> now - d[1] > JOIN_KEEP_NANOS);
        joinOwn.values().removeIf(at -> now - at > JOIN_KEEP_NANOS);
        synchronized (samples) {
            for (Iterator<long[]> it = samples.values().iterator(); it.hasNext(); ) {
                if (now - it.next()[1] > WINDOW_NANOS) {
                    it.remove();
                }
            }
        }
        save(true);
    }

    private void save(boolean async) {
        PeerGuard g = guard;
        if (g == null || !g.takeDirty()) {
            return;
        }
        List<String> lines = g.save();
        Runnable write = () -> {
            try {
                Files.createDirectories(guardFile.getParentFile().toPath());
                Files.write(guardFile.toPath(), lines, StandardCharsets.US_ASCII);
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warning("Cannot write " + guardFile + " (" + e + ")");
            }
        };
        if (async) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, write);
        } else {
            write.run();
        }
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
