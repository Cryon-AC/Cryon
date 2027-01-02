package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.version.Protocols;
import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.logging.Logger;

/**
 * Which Minecraft version each client really plays, in every setup, so no client is judged by the rules of another.
 * <ul>
 *   <li>ViaVersion on this server: PacketEvents reads the client's version from it at the handshake ({@link Session}).</li>
 *   <li>Behind a proxy ({@code bungeecord: true} in spigot.yml, Paper's {@code proxies.velocity}) with ViaVersion on
 *       the proxy: this server only sees the proxy's connection, of its own release. The proxy names the client's own
 *       a moment after the join: ViaVersion on Velocity sends its player details ({@code vv:proxy_details},
 *       {@code send-player-details: true} by default). Until they arrive, at most {@link #PENDING_NANOS} after the
 *       first tick, the session's violations are held; then they are judged (1.8, 1.7) or dropped (1.9+, set up as
 *       1.8: {@link VersionGate} kicks it or the log says so). On a modern server the checks that judge the named
 *       release go on ({@code ModernGates}), from an empty buffer.</li>
 * </ul>
 * Network thread, except {@link #logSetup}.
 */
final class ClientVersions {

    /** ViaVersion's player details from a proxy (ViaVersion's "Server and Player Details Protocol"). */
    static final String VIA_DETAILS = "vv:proxy_details";
    /** How long a session behind a proxy waits for the proxy's word after its first tick. */
    static final long PENDING_NANOS = 2_000_000_000L;

    /**
     * On a modern server the proxy's details, on the connection itself: they may come before the session, which begins
     * as the server's join event is called, and a configuration or a {@code /reload} ends the session alone. Never read
     * on 1.8.8, whose Netty gives a key's name out once, so not again after a {@code /reload}.
     */
    private static final class Kept {
        static final AttributeKey<byte[]> DETAILS = AttributeKey.valueOf("cryon-proxy-details");
    }

    private final Logger log;
    private final CheckService checks;
    private final VersionGate gate;
    private final boolean behindProxy;
    private final boolean viaHere;
    private final AtomicBoolean proxyViaSeen = new AtomicBoolean();
    private final AtomicBoolean detailsSeen = new AtomicBoolean();
    /** Players the proxy named, less those it did not: with ViaVersion it names all. */
    private final AtomicInteger naming = new AtomicInteger();

    ClientVersions(Plugin plugin, CheckService checks, VersionGate gate) {
        this(plugin.getLogger(), checks, gate, behindProxy(),
                plugin.getServer().getPluginManager().getPlugin("ViaVersion") != null);
    }

    ClientVersions(Logger log, CheckService checks, VersionGate gate, boolean behindProxy, boolean viaHere) {
        this.log = log;
        this.checks = checks;
        this.gate = gate;
        this.behindProxy = behindProxy;
        this.viaHere = viaHere;
    }

    /** Every player comes through BungeeCord or Velocity, says this server's config. */
    static boolean behindProxy() {
        return GuardFile.behindBungee() || behindVelocity();
    }

    /** Whether clients of another release than the server's can join: ViaVersion here, or a proxy that may have it. */
    static boolean otherReleases(Plugin plugin) {
        return behindProxy() || plugin.getServer().getPluginManager().getPlugin("ViaVersion") != null;
    }

    /** True with {@code proxies.velocity.enabled: true} in paper-global.yml. */
    private static boolean behindVelocity() {
        try {
            return YamlConfiguration.loadConfiguration(new File("config", "paper-global.yml"))
                    .getBoolean("proxies.velocity.enabled", false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * The client's protocol number at its login. PacketEvents names a release newer than the newest it knows as that
     * one ({@code ClientVersion.getById}); ViaVersion on this server knows the client's own number.
     */
    static int protocol(User user) {
        return protocol(user.getClientVersion(), () -> viaProtocol(user));
    }

    static int protocol(ClientVersion version, IntSupplier via) {
        if (version == null) {
            return -1;
        }
        int known = version.getProtocolVersion();
        return version == ClientVersion.getLatest() ? Math.max(known, via.getAsInt()) : known;
    }

    /** ViaVersion's number for the client, or -1 without ViaVersion on this server. */
    private static int viaProtocol(User user) {
        try {
            return ViaVersionUtil.isAvailable() ? ViaVersionUtil.getProtocolVersion(user) : -1;
        } catch (RuntimeException | LinkageError e) {
            return -1; // not in the pipeline (yet), or a ViaVersion PacketEvents cannot read: its own word stands
        }
    }

    /**
     * Startup: says which setup was found and how each client's version is known in it.
     *
     * @return whether clients of another release than the server's can join
     */
    boolean logSetup() {
        log.info(setupText(behindProxy, viaHere));
        return behindProxy || viaHere;
    }

    static String setupText(boolean behindProxy, boolean viaHere) {
        if (!behindProxy) {
            return viaHere ? "Client versions: ViaVersion runs on this server (no proxy): every client's own version"
                    + " is known at login."
                    : "Client versions: no ViaVersion on this server and no proxy: only clients of its own version"
                    + " can join.";
        }
        return "Client versions: behind a proxy" + (viaHere ? " with ViaVersion on this server too" : "")
                + ". If ViaVersion runs on the proxy, this server only sees its own version, so each client's own version"
                + " is read from ViaVersion's player details on Velocity (send-player-details); a client's flags wait"
                + " up to " + PENDING_NANOS / 1_000_000_000L + " s after it joins for that. The log says when the"
                + " proxy's ViaVersion is found.";
    }

    /** Network thread, before the session's first packet. */
    void onCreate(Session session) {
        if (!behindProxy || session.protocol() != session.engine().protocol()) {
            return;
        }
        session.versionHold.hold();
        session.context().addTickListener((p, nanos) -> onTick(session, nanos));
        if (session.engine().fullPlatform() && checks != null) {
            checks.registry().attachLateVia(session);
        }
    }

    /** Network thread: a modern server's packet on {@link #VIA_DETAILS} from a player without a session yet. */
    void beforeSession(User user, byte[] data) {
        if (behindProxy) {
            keep(user, data);
        }
    }

    /**
     * Network thread, before a packet of a pending session is read: what the proxy said earlier. Never from a listener,
     * whose packet would be half of one release and half of another.
     */
    void beforePacket(Session session) {
        byte[] kept = keep(session.user(), null);
        if (kept != null) {
            onViaDetails(session, kept);
        }
    }

    /** @return what was kept before */
    private static byte[] keep(User user, byte[] data) {
        Object channel = user.getChannel();
        return channel instanceof Channel ? ((Channel) channel).attr(Kept.DETAILS).getAndSet(data) : null;
    }

    /** Network thread: each client tick while the version is pending (one volatile read after). */
    private void onTick(Session session, long nanos) {
        VersionHold hold = session.versionHold;
        if (hold.pending()) {
            if (hold.since == 0L) {
                hold.since = nanos;
            } else if (nanos - hold.since > PENDING_NANOS) {
                // No word from the proxy: the connection is what this server sees.
                naming.decrementAndGet();
                apply(session, session.protocol(), session.versionName(), session.versionSource());
            }
        } else if (hold.stale() && nanos - hold.since > VersionHold.STALE_NANOS
                && session.context().latency().ackedSequence() > hold.namedAfter) {
            // Nothing that was sent or judged before the client was named is left.
            session.context().forgetFailures();
            hold.settle(true, nanos);
        }
    }

    /** Network thread: a plugin message on {@link #VIA_DETAILS} (from the proxy, or a client posing as it). */
    void onViaDetails(Session session, byte[] data) {
        if (!behindProxy || !session.versionPending()) {
            // Without a proxy it is the client's own word; after the version is settled it changes nothing.
            return;
        }
        int protocol = ViaDetails.version(data);
        if (protocol <= 0) {
            return;
        }
        if (naming.incrementAndGet() <= 0 && !session.engine().fullPlatform()) {
            // The proxy named none of the others: without ViaVersion it lets a client's own word through.
            apply(session, session.protocol(), session.versionName(), session.versionSource());
            return;
        }
        if (detailsSeen.compareAndSet(false, true)) {
            log.info("Client versions: the proxy's ViaVersion names each client's version (first: "
                    + session.context().name() + ", " + Protocols.name(protocol) + ")");
        }
        if (!session.engine().fullPlatform()) {
            keep(session.user(), data);
        }
        String name = ViaDetails.name(data);
        apply(session, Protocols.rules(protocol), name == null ? Protocols.name(protocol) : name,
                "ViaVersion on the proxy");
    }

    private void apply(Session session, int protocol, String name, String source) {
        boolean changed = protocol != session.protocol();
        boolean modern = !session.engine().fullPlatform();
        if (changed && modern) {
            named(session, protocol, name, source);
            return;
        }
        // 1.8 and 1.7 are judged by every check (1.7 by 1.7.10's rules from now on); the rest was set up as 1.8.
        boolean judged = modern || protocol == ClientChecks.PROTOCOL_1_8 || Protocols.legacy(protocol)
                || !changed && session.fullChecks();
        List<Violation> held = session.settleVersion(protocol, name, source, judged);
        if (changed) {
            if (Protocols.newerThan18(protocol)) {
                logProxyVia(session, name, source);
            }
            ClientChecks client = session.check(ClientChecks.class);
            if (client != null) {
                client.onVersion(session.context(), protocol, name, judged
                        ? "through ViaRewind on the proxy (" + source + "): every check judges it"
                        : "through ViaVersion on the proxy (" + source + "): judged by its own version's rules");
            }
            if (!judged) {
                gate.onLateVersion(session);
            }
        }
        for (Violation v : held) {
            checks.judgeHeld(session, v);
        }
    }

    /** A modern server's client is of another release than its checks took it for: {@link #onTick} lets them go on. */
    private void named(Session session, int protocol, String name, String source) {
        session.versionHold.since = System.nanoTime();
        session.versionHold.namedAfter = session.context().latency().sentSequence();
        session.nameVersion(protocol, name, source);
        CheckRegistry.dropModern(session);
        logProxyVia(session, name, source);
    }

    private void logProxyVia(Session session, String name, String source) {
        if (proxyViaSeen.compareAndSet(false, true)) {
            log.info("Client versions: ViaVersion runs on the proxy (first: " + session.context().name() + " plays "
                    + name + ", named by " + source + ")");
        }
    }
}
