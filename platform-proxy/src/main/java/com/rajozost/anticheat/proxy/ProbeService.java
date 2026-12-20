package com.rajozost.anticheat.proxy;

import com.rajozost.anticheat.proxyprobe.PeerGuard;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;

import javax.crypto.Mac;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The proxy half of BlinkG: answers a backend's question "is your send queue to this client empty?" by reading the
 * kernel's TCP table ({@code /proc/net/tcp}, {@code tcp6}; Linux) for the client's socket.
 *
 * <p>Questions are queued from the proxy's network thread ({@link #ask}, O(1)) and answered by one daemon thread every
 * {@value #TICK_MS} ms, at least {@value #SETTLE_MS} ms after they arrived, so the transaction that came before the
 * question on the same connection has been written to the client's socket before the table is read. One table read
 * answers every waiting question. Nothing is read while nobody asks (the backend asks only while a transaction has
 * been unanswered for 400 ms). At most one question per player waits; at most {@value #MAX_PENDING} in total.
 *
 * <p>Only a peer that is the player's own machine is read ({@link PeerGuard}, in memory): not a private address, not
 * one address used by two accounts (a host's TCP proxy in front without PROXY protocol), not before two players were
 * online together from two addresses of their own, and not a peer under {@value #MIN_CLIENT_RTT_MICROS} µs away (same
 * data centre: a proxy, not a player). Every other answer is unknown.
 */
public final class ProbeService {

    /** One question: who asks, which socket, and how to send the answer back on the same server connection. */
    public interface Asker {
        UUID player();

        /** The client's address as the proxy's socket sees it, or null when that is not the client (HAProxy). */
        InetSocketAddress client();

        /** The proxy's listening port the client connected to, or -1 if unknown. */
        int localPort();

        void answer(byte[] reply);

        /** PingSpoofC: the kernel's smoothed round trip in µs to the client, or -1 if it cannot be read. */
        default long clientRttMicros() {
            return -1L;
        }

        /** PingSpoofC: the kernel's smoothed round trip in µs to the backend asking, or -1. */
        default long backendRttMicros() {
            return -1L;
        }

        /** The client's own protocol number at the proxy (ViaVersion on the proxy hides it from the backend). */
        default int protocol() {
            return ProbeProtocol.INVALID;
        }
    }

    static final int TICK_MS = 25;
    static final int SETTLE_MS = 20;
    static final long MIN_CLIENT_RTT_MICROS = 1_000L;
    static final int EXPIRE_MS = 2_000;
    static final int MAX_PENDING = 4_096;
    private static final String[] PROC_TABLES = {"/proc/net/tcp", "/proc/net/tcp6"};

    private static final class Pending {
        final Asker asker;
        final long nonce;
        final long arrived;
        final String[] keys;
        final String port;
        byte status = ProbeProtocol.UNKNOWN;

        Pending(Asker asker, long nonce, long arrived, String[] keys, String port) {
            this.asker = asker;
            this.nonce = nonce;
            this.arrived = arrived;
            this.keys = keys;
            this.port = port;
        }
    }

    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Mac mac;
    private final Consumer<String> info;
    private final Consumer<String> warn;
    private final String[] tables;
    private final boolean readable;
    private volatile boolean broken;
    private volatile boolean rttWarned;
    private ScheduledExecutorService worker;
    private final PeerGuard guard;

    public ProbeService(String secret, Consumer<String> info, Consumer<String> warn) {
        this(secret, info, warn, PROC_TABLES);
    }

    /** Tests: read these files instead of the kernel's tables. */
    ProbeService(String secret, Consumer<String> info, Consumer<String> warn, String[] tables) {
        this(secret, info, warn, tables, new PeerGuard(null));
    }

    /** Tests: also this guard (e.g. one that already saw direct connections). */
    ProbeService(String secret, Consumer<String> info, Consumer<String> warn, String[] tables, PeerGuard guard) {
        this.guard = guard;
        this.mac = ProbeProtocol.mac(secret);
        this.info = info;
        this.warn = warn;
        this.tables = tables;
        this.readable = new File(tables[0]).canRead();
    }

    public void start() {
        if (!readable) {
            warn.accept("BlinkG: no " + tables[0] + " (not Linux): every answer is 'unknown', BlinkG cannot judge");
        } else {
            info.accept("BlinkG: answering backends from " + tables[0] + " and " + tables[1]);
        }
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "AntiCheat189-Proxy-probe");
            t.setDaemon(true);
            return t;
        });
        worker.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (worker != null) {
            worker.shutdownNow();
        }
        pending.clear();
    }

    /** Network thread: queue a question. A second one for the same player while the first waits is dropped. */
    public void ask(Asker asker, long nonce) {
        if (pending.size() >= MAX_PENDING) {
            return;
        }
        InetSocketAddress client = ownClient(asker);
        String[] keys = client == null ? null : keys(client);
        int port = asker.localPort();
        pending.putIfAbsent(asker.player(), new Pending(asker, nonce, System.nanoTime(), keys,
                port > 0 ? String.format(":%04X", port) : null));
    }

    /**
     * Network thread: the backend asks which version the client really joined the proxy with; answered at once. Not
     * answered when the proxy does not know it.
     */
    public void askVersion(Asker asker, long nonce) {
        int protocol = asker.protocol();
        if (protocol < 0) {
            return;
        }
        byte[] reply;
        synchronized (mac) {
            reply = ProbeProtocol.versionReply(mac, asker.player(), nonce, protocol);
        }
        try {
            asker.answer(reply);
        } catch (RuntimeException e) {
            // The player left or switched servers meanwhile.
        }
    }

    /**
     * Network thread: PingSpoofC's question, answered at once (two {@code getsockopt} calls, no table read). The
     * answer is {@link ProbeProtocol#UNKNOWN} with zeros when either round trip cannot be read.
     */
    public void askRtt(Asker asker, long nonce) {
        InetSocketAddress own = ownClient(asker);
        long client = own == null ? -1L : asker.clientRttMicros();
        if (client > 0 && client < MIN_CLIENT_RTT_MICROS) {
            // Closer than any player's home: a machine in front of the proxy that terminates TCP.
            guard.markShared(own.getAddress());
            client = -1L;
        }
        long backend = asker.backendRttMicros();
        boolean known = client > 0 && backend >= 0;
        byte[] reply;
        synchronized (mac) {
            reply = ProbeProtocol.rttReply(mac, asker.player(), nonce, known ? ProbeProtocol.ACKED : ProbeProtocol.UNKNOWN,
                    known ? client : 0L, known ? backend : 0L);
        }
        if (!known && !rttWarned) {
            rttWarned = true;
            warn.accept("PingSpoofC: cannot read the kernel's TCP round trip (proxy not on Linux epoll, or HAProxy/"
                    + "TCPShield in front): PingSpoofC is not judged");
        }
        try {
            asker.answer(reply);
        } catch (RuntimeException e) {
            // The player left or switched servers meanwhile.
        }
    }

    /** The client's address when the socket's peer is the player's own machine, else null. */
    private InetSocketAddress ownClient(Asker asker) {
        InetSocketAddress client = asker.client();
        if (client == null || client.getAddress() == null
                || guard.judge(client.getAddress(), asker.player(), System.nanoTime()) != PeerGuard.Verdict.OWN) {
            return null;
        }
        return client;
    }

    private void tick() {
        tick(System.nanoTime());
    }

    /** One round of the worker at {@code now} (package-private for tests). */
    void tick(long now) {
        try {
            if (pending.isEmpty()) {
                return;
            }
            List<Pending> ready = new ArrayList<>();
            Map<String, Pending> wanted = new HashMap<>();
            for (Iterator<Pending> it = pending.values().iterator(); it.hasNext(); ) {
                Pending p = it.next();
                long age = now - p.arrived;
                if (age < SETTLE_MS * 1_000_000L) {
                    continue;
                }
                it.remove();
                ready.add(p);
                if (p.keys != null && age < EXPIRE_MS * 1_000_000L) {
                    for (String key : p.keys) {
                        wanted.put(key, p);
                    }
                }
            }
            if (!wanted.isEmpty() && readable && !broken) {
                read(wanted);
            }
            for (Pending p : ready) {
                try {
                    byte[] reply;
                    synchronized (mac) {
                        reply = ProbeProtocol.reply(mac, p.asker.player(), p.nonce, p.status);
                    }
                    p.asker.answer(reply);
                } catch (RuntimeException e) {
                    // The player left or switched servers meanwhile: nobody to answer.
                }
            }
        } catch (RuntimeException e) {
            warn.accept("BlinkG: probe failed: " + e);
        }
    }

    private void read(Map<String, Pending> wanted) {
        for (String table : tables) {
            try (BufferedReader in = new BufferedReader(new FileReader(table))) {
                in.readLine();
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.trim().split("\\s+", 6);
                    if (f.length < 5 || !"01".equals(f[3])) {
                        continue;
                    }
                    Pending p = wanted.get(f[2]);
                    if (p == null || (p.port != null && !f[1].endsWith(p.port))) {
                        continue;
                    }
                    byte status = f[4].startsWith("00000000:") ? ProbeProtocol.ACKED : ProbeProtocol.QUEUED;
                    if (p.status != ProbeProtocol.QUEUED) {
                        // Two rows for one client (should not happen): any queued byte wins.
                        p.status = status;
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (table.equals(tables[0])) {
                    broken = true;
                    warn.accept("BlinkG: cannot read " + table + " (" + e + "): every answer is 'unknown'");
                }
            }
        }
    }

    /** The rem_address column for this address: IPv4, IPv4-mapped IPv6 (dual-stack listener), or IPv6. */
    static String[] keys(InetSocketAddress address) {
        byte[] b = address.getAddress().getAddress();
        String port = String.format(":%04X", address.getPort());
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
        return String.format("%02X%02X%02X%02X", b[at + 3] & 0xFF, b[at + 2] & 0xFF, b[at + 1] & 0xFF, b[at] & 0xFF);
    }
}
