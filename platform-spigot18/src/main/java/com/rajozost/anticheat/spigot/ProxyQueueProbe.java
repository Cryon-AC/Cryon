package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPluginMessage;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import javax.crypto.Mac;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * BlinkG behind BungeeCord/Velocity: the proxy owns the client's TCP connection, so this server asks the proxy
 * (AntiCheat189-Proxy) instead of reading its own table. While a player has an own transaction unanswered for
 * {@value TcpQueueProbe#PENDING_MS} ms or more, a question ({@link ProbeProtocol#request}) goes out on the player's
 * connection every 100 ms, behind that transaction; the proxy reads it only after forwarding the transaction, checks
 * its send queue to the client, and answers signed on the same connection. An answer "acked" is the same proof as an
 * empty local queue: {@link LagChecks#kernelAcked} at the time the question was sent (the queue was empty at some
 * moment after it, so the transaction's age is never overstated).
 *
 * <p>One question per player in flight (a lost one is retried after 1 s). Questions and answers are handled on the
 * player's network thread; the 100 ms timer only picks the players. If the proxy never answers (plugin missing), it
 * stops asking after {@value #GIVE_UP} questions so clients are not sent a channel nobody handles.
 *
 * <p>PingSpoofC: once a second every player is also asked for the proxy's kernel TCP round trips (to the client and
 * to this server), answered signed at once by the proxy; {@link PingSpoofChecks#kernelRtt} compares them with the
 * game's round trip. A proxy plugin too old to answer this is given up on separately after {@value #GIVE_UP}
 * questions.
 */
final class ProxyQueueProbe {

    private static final long RETRY_NANOS = 1_000_000_000L;
    static final int GIVE_UP = 50;
    private static final int UNKNOWN_WARN = 20;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final ThreadLocal<Mac> macs;
    private final AtomicInteger unanswered = new AtomicInteger();
    private final AtomicInteger unknown = new AtomicInteger();
    private final AtomicBoolean answered = new AtomicBoolean();
    private final AtomicBoolean proved = new AtomicBoolean();
    private final AtomicBoolean badWarned = new AtomicBoolean();
    private volatile boolean givenUp;
    private BukkitTask sampler;
    private BukkitTask rttSampler;
    private final AtomicInteger rttUnanswered = new AtomicInteger();
    private final AtomicBoolean rttAnswered = new AtomicBoolean();
    private final AtomicBoolean rttKnown = new AtomicBoolean();
    private final AtomicInteger rttUnknown = new AtomicInteger();
    private volatile boolean rttGivenUp;

    ProxyQueueProbe(JavaPlugin plugin, SessionRegistry sessions, CheckService checks, String secret) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        ProbeProtocol.mac(secret);
        this.macs = ThreadLocal.withInitial(() -> ProbeProtocol.mac(secret));
    }

    private volatile ClientVersions versions;

    /** Where the proxy's signed answers about client versions go. */
    void setVersions(ClientVersions versions) {
        this.versions = versions;
    }

    /** Network thread: ask the proxy once which version this client joined it with (ClientVersions). */
    void askVersion(Session session) {
        long nonce = ThreadLocalRandom.current().nextLong();
        session.versionNonce = nonce;
        session.user().sendPacketSilently(new WrapperPlayServerPluginMessage(ProbeProtocol.CHANNEL,
                ProbeProtocol.versionRequest(nonce)));
    }

    /** Network thread: a version reply. */
    private void onVersionReply(Session session, byte[] data) {
        ClientVersions v = versions;
        if (v == null || !session.versionAsked || session.versionSigned) {
            return;
        }
        int protocol = ProbeProtocol.verifyVersionReply(macs.get(), session.context().uuid(), session.versionNonce, data);
        if (protocol != ProbeProtocol.INVALID) {
            v.onSignedVersion(session, protocol);
        }
    }

    void start() {
        plugin.getLogger().info("BlinkG: behind a proxy, asking AntiCheat189-Proxy for the client's TCP send queue");
        sampler = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::sample, 2L, 2L);
        rttSampler = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::sampleRtt, 20L, 20L);
    }

    void stop() {
        if (sampler != null) {
            sampler.cancel();
        }
        if (rttSampler != null) {
            rttSampler.cancel();
        }
    }

    /** Async, once a second: PingSpoofC asks for every player's kernel round trips on its network thread. */
    private void sampleRtt() {
        if (rttGivenUp || !checks.config().get(CheckType.PINGSPOOF_C).enabled) {
            return;
        }
        for (Session session : sessions.all()) {
            if (session.check(PingSpoofChecks.class) != null) {
                ChannelHelper.runInEventLoop(session.user().getChannel(), () -> askRtt(session));
            }
        }
    }

    /** Network thread. */
    private void askRtt(Session session) {
        long now = System.nanoTime();
        if (rttGivenUp || (session.rttOutstanding && now - session.rttSent < 3 * RETRY_NANOS)) {
            return;
        }
        if (!rttAnswered.get() && rttUnanswered.incrementAndGet() > GIVE_UP) {
            rttGivenUp = true;
            plugin.getLogger().warning("PingSpoofC: no answer from the proxy to " + GIVE_UP + " round-trip questions."
                    + " Update AntiCheat189-Proxy on the proxy to this build. Not asking again until restart.");
            return;
        }
        long nonce = ThreadLocalRandom.current().nextLong();
        session.rttNonce = nonce;
        session.rttSent = now;
        session.rttOutstanding = true;
        session.user().sendPacketSilently(new WrapperPlayServerPluginMessage(ProbeProtocol.CHANNEL,
                ProbeProtocol.rttRequest(nonce)));
    }

    /** Network thread: a round-trip reply. */
    private void onRttReply(Session session, byte[] data) {
        if (!session.rttOutstanding
                || ProbeProtocol.verifyRttReply(macs.get(), session.context().uuid(), session.rttNonce, data)
                == ProbeProtocol.INVALID) {
            return;
        }
        session.rttOutstanding = false;
        if (rttAnswered.compareAndSet(false, true)) {
            plugin.getLogger().info("PingSpoofC: AntiCheat189-Proxy answers round-trip questions");
        }
        if (data[10] != ProbeProtocol.ACKED) {
            if (!rttKnown.get() && rttUnknown.incrementAndGet() == UNKNOWN_WARN) {
                plugin.getLogger().warning("PingSpoofC: the proxy cannot read its clients' TCP round trip (not Linux"
                        + " epoll, or HAProxy/TCPShield in front of it): PingSpoofC is not judged");
            }
            return;
        }
        rttKnown.set(true);
        PingSpoofChecks pingSpoof = session.check(PingSpoofChecks.class);
        if (pingSpoof != null) {
            pingSpoof.kernelRtt(session.context(), System.nanoTime(), ProbeProtocol.clientRttMicros(data) * 1_000L,
                    ProbeProtocol.backendRttMicros(data) * 1_000L);
        }
    }

    /** Async: picks the players with a transaction pending long enough and asks on their network thread. */
    private void sample() {
        boolean blink = checks.config().get(CheckType.BLINK_G).enabled;
        boolean hold = checks.config().get(CheckType.PINGSPOOF_D).enabled;
        if (givenUp || (!blink && !hold)) {
            return;
        }
        long now = System.nanoTime();
        long min = (hold ? PingSpoofChecks.D_PENDING_MS : TcpQueueProbe.PENDING_MS) * 1_000_000L;
        for (Session session : sessions.all()) {
            if ((session.check(LagChecks.class) != null || session.check(PingSpoofChecks.class) != null)
                    && session.context().latency().oldestPendingAgeNanos(now) >= min) {
                ChannelHelper.runInEventLoop(session.user().getChannel(), () -> ask(session));
            }
        }
    }

    /** Network thread. */
    private void ask(Session session) {
        long now = System.nanoTime();
        if (givenUp || (session.proxyOutstanding && now - session.proxySent < RETRY_NANOS)) {
            return;
        }
        if (!answered.get() && unanswered.incrementAndGet() > GIVE_UP) {
            givenUp = true;
            plugin.getLogger().warning("BlinkG: no answer from the proxy to " + GIVE_UP + " questions. Is"
                    + " AntiCheat189-Proxy installed on the proxy, with the same secret as blinkg-proxy.secret here?"
                    + " Not asking again until restart; Blink In is not judged.");
            return;
        }
        long nonce = ThreadLocalRandom.current().nextLong();
        session.proxyNonce = nonce;
        session.proxySent = now;
        session.proxyOutstanding = true;
        session.user().sendPacketSilently(new WrapperPlayServerPluginMessage(ProbeProtocol.CHANNEL,
                ProbeProtocol.request(nonce)));
    }

    /** Network thread: a plugin message on {@link ProbeProtocol#CHANNEL} from this player's connection. */
    void onMessage(Session session, byte[] data) {
        if (ProbeProtocol.isRttReply(data)) {
            onRttReply(session, data);
            return;
        }
        if (ProbeProtocol.isVersionReply(data)) {
            onVersionReply(session, data);
            return;
        }
        if (!session.proxyOutstanding) {
            return;
        }
        int status = ProbeProtocol.verifyReply(macs.get(), session.context().uuid(), session.proxyNonce, data);
        if (status == ProbeProtocol.INVALID) {
            if (ProbeProtocol.isReply(data) && ProbeProtocol.nonce(data) == session.proxyNonce
                    && badWarned.compareAndSet(false, true)) {
                plugin.getLogger().warning("BlinkG: the proxy's answer has a wrong signature: blinkg-proxy.secret here"
                        + " differs from the secret in the proxy's AntiCheat189-Proxy config.properties");
            }
            return;
        }
        session.proxyOutstanding = false;
        if (answered.compareAndSet(false, true)) {
            plugin.getLogger().info("BlinkG: AntiCheat189-Proxy answers (first answer for " + session.context().name()
                    + ")");
        }
        if (status == ProbeProtocol.UNKNOWN) {
            if (!proved.get() && unknown.incrementAndGet() == UNKNOWN_WARN) {
                plugin.getLogger().warning("BlinkG: the proxy cannot see its clients' sockets (not Linux, or"
                        + " HAProxy/TCPShield in front of it): Blink In is not judged");
            }
            return;
        }
        proved.set(true);
        LagChecks lag = session.check(LagChecks.class);
        if (status == ProbeProtocol.ACKED && lag != null && checks.config().get(CheckType.BLINK_G).enabled) {
            lag.kernelAcked(session.context(), session.proxySent);
        }
        PingSpoofChecks pingSpoof = session.check(PingSpoofChecks.class);
        if (status == ProbeProtocol.ACKED && pingSpoof != null) {
            // PingSpoofD: what was written before the question was acknowledged before the proxy answered (now).
            pingSpoof.kernelAcked(session.context(), session.proxySent, System.nanoTime());
        }
    }
}
