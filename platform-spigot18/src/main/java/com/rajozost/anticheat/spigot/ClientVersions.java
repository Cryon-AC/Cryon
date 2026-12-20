package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Which Minecraft version each client really plays, in every setup, so no client is judged by the rules of another.
 * <ul>
 *   <li>ViaVersion on this server: PacketEvents reads the client's version from it at the handshake ({@link Session}).</li>
 *   <li>Behind a proxy ({@code bungeecord: true} in spigot.yml) with ViaVersion on the proxy: this server only sees the
 *       proxy's 1.8 connection. The proxy names the client's own version a moment after the join: ViaVersion on
 *       Velocity sends its player details ({@code vv:proxy_details}, {@code send-player-details: true} by default),
 *       and AntiCheat189-Proxy answers a signed question ({@code blinkg-proxy.secret}). Until the first of them
 *       arrives, at most {@link #PENDING_NANOS} after the first tick, the session's violations are held; then they are
 *       judged (1.8, 1.7) or dropped (1.9+, set up as 1.8: {@link VersionGate} kicks it or the log says so).</li>
 * </ul>
 * A signed answer wins over ViaVersion's message, which a client could send itself through a proxy without ViaVersion.
 * Network thread, except {@link #logSetup}.
 */
final class ClientVersions {

    /** ViaVersion's player details from a proxy (ViaVersion's "Server and Player Details Protocol"). */
    static final String VIA_DETAILS = "vv:proxy_details";
    /** How long a session behind a proxy waits for the proxy's word after its first tick. */
    static final long PENDING_NANOS = 2_000_000_000L;
    private static final int UNANSWERED_WARN = 20;

    private final Plugin plugin;
    private final Logger log;
    private final CheckService checks;
    private final VersionGate gate;
    private final boolean behindProxy;
    private final boolean viaHere;
    private volatile ProxyQueueProbe probe;
    private final AtomicBoolean proxyViaSeen = new AtomicBoolean();
    private final AtomicBoolean detailsSeen = new AtomicBoolean();
    private final AtomicBoolean forgedWarned = new AtomicBoolean();
    private final AtomicBoolean signedSeen = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicInteger unanswered = new java.util.concurrent.atomic.AtomicInteger();

    ClientVersions(Plugin plugin, CheckService checks, VersionGate gate) {
        this(plugin, checks, gate, readBungee(), plugin.getServer().getPluginManager().getPlugin("ViaVersion") != null);
    }

    ClientVersions(Plugin plugin, CheckService checks, VersionGate gate, boolean behindProxy, boolean viaHere) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.checks = checks;
        this.gate = gate;
        this.behindProxy = behindProxy;
        this.viaHere = viaHere;
    }

    private static boolean readBungee() {
        try {
            return YamlConfiguration.loadConfiguration(new File("spigot.yml")).getBoolean("settings.bungeecord", false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** AntiCheat189-Proxy's signed answers (null when {@code blinkg-proxy.secret} is not set). */
    void setProbe(ProxyQueueProbe probe) {
        this.probe = probe;
    }

    /** Startup: which setup was found and how each client's version is known in it. */
    void logSetup() {
        log.info(setupText(behindProxy, viaHere, probe != null));
    }

    static String setupText(boolean behindProxy, boolean viaHere, boolean signed) {
        String how = signed ? "AntiCheat189-Proxy's signed answer, or ViaVersion's player details on Velocity"
                : "ViaVersion's player details on Velocity (send-player-details), or AntiCheat189-Proxy with"
                + " blinkg-proxy.secret";
        if (!behindProxy) {
            return viaHere ? "Client versions: ViaVersion runs on this server (no proxy): every client's own version"
                    + " is known at login."
                    : "Client versions: no ViaVersion on this server and no proxy: only 1.8 clients can join.";
        }
        return "Client versions: behind a proxy" + (viaHere ? " with ViaVersion on this server too" : "")
                + ". If ViaVersion runs on the proxy, this server only sees 1.8, so each client's own version is read"
                + " from " + how + "; a client's flags wait up to " + PENDING_NANOS / 1_000_000_000L
                + " s after it joins for that. The log says when the proxy's ViaVersion is found.";
    }

    /** Network thread, before the session's first packet. */
    void onCreate(Session session) {
        if (behindProxy && session.protocol() == ClientChecks.PROTOCOL_1_8) {
            session.holdForVersion();
            session.context().addTickListener((p, nanos) -> onTick(session, nanos));
            if (checks != null) {
                checks.attachLateVia(session);
            }
        }
    }

    /** Network thread: each client tick while the version is pending (one volatile read after). */
    private void onTick(Session session, long nanos) {
        if (!session.versionPending()) {
            return;
        }
        if (session.versionPendingSince == 0L) {
            session.versionPendingSince = nanos;
            ProxyQueueProbe p = probe;
            if (p != null && !session.versionAsked) {
                session.versionAsked = true;
                p.askVersion(session);
            }
            return;
        }
        if (nanos - session.versionPendingSince > PENDING_NANOS) {
            if (probe != null && session.versionAsked && !signedSeen.get()
                    && unanswered.incrementAndGet() == UNANSWERED_WARN) {
                log.warning("Client versions: AntiCheat189-Proxy did not answer " + UNANSWERED_WARN + " version"
                        + " questions. Update it on the proxy to this build.");
            }
            // No word from the proxy: the connection is what this server sees.
            apply(session, session.protocol(), session.versionName(), session.versionSource());
        }
    }

    /** Network thread: a plugin message on {@link #VIA_DETAILS} (from the proxy, or a client posing as it). */
    void onViaDetails(Session session, byte[] data) {
        if (!behindProxy || session.versionSigned || !session.versionPending()) {
            // Without a proxy it is the client's own word; after the version is settled it changes nothing.
            return;
        }
        int protocol = ViaDetails.version(data);
        if (protocol <= 0) {
            return;
        }
        if (detailsSeen.compareAndSet(false, true)) {
            log.info("Client versions: the proxy's ViaVersion names each client's version (first: "
                    + session.context().name() + ", " + Protocols.name(protocol) + ")");
        }
        String name = ViaDetails.name(data);
        apply(session, protocol, name == null ? Protocols.name(protocol) : name, "ViaVersion on the proxy");
    }

    /** Network thread: AntiCheat189-Proxy's signed answer: the client's protocol at the proxy. */
    void onSignedVersion(Session session, int protocol) {
        session.versionSigned = true;
        signedSeen.set(true);
        if (!session.versionPending() && protocol != session.protocol()) {
            if (forgedWarned.compareAndSet(false, true)) {
                log.warning("Client versions: " + session.context().name() + " sent ViaVersion's player details for "
                        + session.versionName() + ", the proxy says " + Protocols.name(protocol)
                        + ": the client wrote them itself. The proxy's word counts.");
            }
        } else if (!session.versionPending()) {
            return;
        }
        apply(session, protocol, Protocols.name(protocol), "AntiCheat189-Proxy");
    }

    private void apply(Session session, int protocol, String name, String source) {
        boolean changed = protocol != session.protocol();
        // 1.8 and 1.7 are judged by every check (1.7 by 1.7.10's rules from now on); the rest was set up as 1.8.
        boolean judged = protocol == ClientChecks.PROTOCOL_1_8 || Protocols.legacy(protocol)
                || !changed && session.fullChecks();
        List<Violation> held = session.settleVersion(protocol, name, source, judged);
        if (changed) {
            if (Protocols.newerThan18(protocol) && proxyViaSeen.compareAndSet(false, true)) {
                log.info("Client versions: ViaVersion runs on the proxy (first: " + session.context().name()
                        + " plays " + name + ", named by " + source + ")");
            }
            ClientChecks client = session.check(ClientChecks.class);
            if (client != null) {
                client.onVersion(session.context(), protocol, name, judged
                        ? "through ViaRewind on the proxy (" + source + "): every check judges it"
                        : "through ViaVersion on the proxy (" + source + "): the server set it up as 1.8, so only"
                        + " the Client checks and ReachA/B, HitboxA/B judge it");
            }
            if (!judged) {
                gate.onLateVersion(session);
            }
        }
        for (Violation v : held) {
            checks.judgeHeld(session, v);
        }
    }
}
