package com.rajozost.anticheat.live.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * A TCP relay between one bot and the server that adds a link's delay: each direction holds every read for
 * {@code oneWayMs} plus jitter, and with {@code lossPercent} a read waits a retransmission on top (200-400 ms, as a
 * lost segment waits for the kernel's RTO). TCP is in order, so a held read holds every read after it: nothing is
 * reordered or dropped, a loss is a stall followed by a burst, as on a real link. Reads are the bytes that arrived
 * together (the server flushes each packet, so usually one packet, sometimes a few). The jitter is that of the moment
 * ({@link Jitter}), however much is sent.
 *
 * <p>The bot connects to {@link #port} instead of the server; the server sees a connection from 127.0.0.1 as before.
 * Seeded: the same seed gives the same sequence of delays.
 */
public final class LagProxy implements Closeable {

    /** A link: delay each way, jitter each way (uniform within +-), loss per read. */
    public static final class Profile {
        public final String name;
        public final int oneWayMs;
        public final int jitterMs;
        public final double lossPercent;
        /** Losses are resent as TCP does ({@link #fastRetransmit()}), not always after a timeout. */
        private boolean fast;
        /** Uploads on the player's line ({@link Upload}): one after this many seconds, for this many, by this much. */
        private double uploadEvery;
        private double uploadFor;
        private double uploadMs;

        /**
         * A lost read is resent as the sender's kernel does it, or at the retransmission timeout if that is sooner: the
         * round trip plus 200 ms (the server, Linux) or 300 ms (the client, Windows). Linux resends once one later read
         * is acknowledged and a round trip and a quarter have passed (RACK, RFC 8985: {@code tcp_recovery}), the
         * client once three later ones are. Without this every loss waits 200-400 ms, which a busy stream never does.
         */
        public Profile fastRetransmit() {
            fast = true;
            return this;
        }

        /** Every {@code every} seconds an upload of about {@code lasts} seconds keeps the way up waiting by up to {@code ms}. */
        public Profile uploads(double every, double lasts, double ms) {
            uploadEvery = every;
            uploadFor = lasts;
            uploadMs = ms;
            return this;
        }

        public boolean uploads() {
            return uploadMs > 0.0D;
        }

        public Profile(String name, int oneWayMs, int jitterMs, double lossPercent) {
            this.name = name;
            this.oneWayMs = oneWayMs;
            this.jitterMs = jitterMs;
            this.lossPercent = lossPercent;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s (%d ms RTT, +-%d ms jitter each way, %.0f %% loss)", name,
                    2 * oneWayMs, jitterMs, lossPercent)
                    + (uploadMs == 0.0D ? "" : String.format(Locale.ROOT, ", uploads of %.0f ms", uploadMs));
        }
    }

    /** A lost segment waits at least the Linux minimum RTO (200 ms) for its retransmission. */
    static final int STALL_MIN_MS = 200;
    static final int STALL_MAX_MS = 400;

    public final int port;
    public final Profile profile;
    private final ServerSocket listener;
    private final InetSocketAddress target;
    /** The address the server sees; null = any of this machine's. */
    private final InetAddress from;
    private final long seed;
    private volatile boolean closed;
    private volatile Socket client;
    private volatile Socket upstream;
    /** Reads held for a loss, both directions (for the report). */
    private final AtomicInteger stalls = new AtomicInteger();

    public LagProxy(int targetPort, Profile profile, long seed) throws IOException {
        this(new InetSocketAddress(InetAddress.getLoopbackAddress(), targetPort), null, profile, seed);
    }

    /** A machine on the player's way that ends its connection (a gaming VPN) and goes on from {@code from}. */
    public LagProxy(InetSocketAddress target, InetAddress from, Profile profile, long seed) throws IOException {
        this.target = target;
        this.from = from;
        this.profile = profile;
        this.seed = seed;
        listener = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        Thread accept = new Thread(this::accept, "lag-accept-" + port);
        accept.setDaemon(true);
        accept.start();
    }

    /**
     * How much later or sooner than the line's delay a read arrives: a matter of when it left, not of what else did. The
     * line has one queue for each {@link #SLOT_NANOS}, and nothing overtakes: what leaves after a slot arrives no sooner
     * than what left at its end, also when nothing did. Drawn for the reads that there are, a line that carries more
     * would be slower (in order, each waits for the slowest before it), so every fight would slow it down as a lag switch
     * does (#478): by 20 ms with a delay for each read, by 14 ms with one for each 25 ms in which something was read.
     */
    static final class Jitter {
        /** A tick: every tick of the server and of the client has a delay of its own. */
        static final long SLOT_NANOS = 50_000_000L;
        private final Random random;
        private final double most;
        private boolean started;
        private long slotEnd;
        private long nanos;
        /** When a read without any delay that left at the last slot's end arrives. */
        private long held;

        Jitter(Random random, int mostMs) {
            this.random = random;
            this.most = mostMs * 1_000_000.0D;
        }

        /** For a read at {@code now}. */
        long at(long now) {
            if (!started) {
                started = true;
                slotEnd = now + SLOT_NANOS;
                nanos = draw();
                held = now + nanos;
            }
            while (now >= slotEnd) {
                held = Math.max(held, slotEnd + nanos);
                slotEnd += SLOT_NANOS;
                nanos = draw();
            }
            return Math.max(nanos, held - now);
        }

        private long draw() {
            return (long) (most * (2.0D * random.nextDouble() - 1.0D));
        }
    }

    /** An upload on the same line: it fills the queue within a second and a half, and lets go when it ends. */
    private static final class Upload {
        private final Profile profile;
        private final Random random;
        private long from;
        private long to;

        Upload(Profile profile, Random random) {
            this.profile = profile;
            this.random = random;
            next(System.nanoTime());
        }

        private void next(long after) {
            from = after + (long) (profile.uploadEvery * (0.5D + random.nextDouble()) * 1e9);
            to = from + (long) (profile.uploadFor * (0.5D + random.nextDouble()) * 1e9);
        }

        /** What a packet written at {@code now} waits. */
        long at(long now) {
            if (now - to >= 0L) {
                next(now);
            }
            return now - from < 0L ? 0L : (long) (profile.uploadMs * 1e6 * Math.min(1.0D, (now - from) / 1.5e9));
        }
    }

    /** One connection at a time (a bot that rejoins gets the next accept). */
    private void accept() {
        int n = 0;
        while (!closed) {
            try {
                Socket c = listener.accept();
                Socket u = new Socket();
                if (from != null) {
                    u.bind(new InetSocketAddress(from, 0));
                }
                u.connect(target, 10_000);
                c.setTcpNoDelay(true);
                u.setTcpNoDelay(true);
                client = c;
                upstream = u;
                pump(c.getInputStream(), u.getOutputStream(), c, u, "up", seed * 31 + 2 * n);
                pump(u.getInputStream(), c.getOutputStream(), c, u, "down", seed * 31 + 2 * n + 1);
                n++;
            } catch (IOException e) {
                if (!closed) {
                    closed = true;
                }
                return;
            }
        }
    }

    /** One direction: a reader that stamps each read with its release time and a writer that releases in order. */
    private void pump(InputStream in, OutputStream out, Socket a, Socket b, String dir, long seed) {
        if (profile.fast) {
            pumpFast(in, out, a, b, dir, new Random(seed));
            return;
        }
        Random random = new Random(seed);
        Jitter jitter = new Jitter(random, profile.jitterMs);
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[1 << 16];
            long lastDue = 0L;
            try {
                int r;
                while ((r = in.read(buf)) >= 0) {
                    long now = System.nanoTime();
                    long delayNanos = profile.oneWayMs * 1_000_000L + jitter.at(now);
                    if (random.nextDouble() * 100.0D < profile.lossPercent) {
                        delayNanos += (STALL_MIN_MS + random.nextInt(STALL_MAX_MS - STALL_MIN_MS + 1)) * 1_000_000L;
                        stalls.incrementAndGet();
                    }
                    long due = Math.max(lastDue, now + Math.max(0L, delayNanos));
                    lastDue = due;
                    byte[] chunk = new byte[r];
                    System.arraycopy(buf, 0, chunk, 0, r);
                    synchronized (queue) {
                        queue.addLast(new Object[] {due, chunk});
                        queue.notifyAll();
                    }
                }
            } catch (IOException ignored) {
                // closed
            }
            synchronized (queue) {
                queue.addLast(new Object[] {Long.MIN_VALUE, null});
                queue.notifyAll();
            }
        }, "lag-" + dir + "-read-" + port);
        Thread writer = new Thread(() -> {
            try {
                while (true) {
                    Object[] e;
                    synchronized (queue) {
                        while (queue.isEmpty()) {
                            queue.wait();
                        }
                        e = queue.pollFirst();
                    }
                    if (e[1] == null) {
                        break;
                    }
                    long due = (Long) e[0];
                    long wait;
                    while ((wait = due - System.nanoTime()) > 0) {
                        LockSupport.parkNanos(wait);
                    }
                    out.write((byte[]) e[1]);
                    out.flush();
                }
            } catch (IOException | InterruptedException ignored) {
                // closed
            }
            // The other side closed: pass it on, as the kernel would.
            closeQuietly(a);
            closeQuietly(b);
        }, "lag-" + dir + "-write-" + port);
        reader.setDaemon(true);
        writer.setDaemon(true);
        reader.start();
        writer.start();
    }

    /** One read on its way: released in order, at {@link #due} at the earliest. */
    private static final class Segment {
        long due;
        byte[] data;
        /** When a resend can arrive at the earliest, if later reads bring one. */
        long resent;
        /** Reads still missing until a fast retransmit; 0 for a read that was not lost (or was resent). */
        int missing;
    }

    /** {@link #pump} with TCP's own loss recovery ({@link Profile#fastRetransmit}). */
    private void pumpFast(InputStream in, OutputStream out, Socket a, Socket b, String dir, Random random) {
        Jitter jitter = new Jitter(random, profile.jitterMs);
        ArrayDeque<Segment> queue = new ArrayDeque<>();
        long oneWay = profile.oneWayMs * 1_000_000L;
        boolean linux = !"up".equals(dir);
        Upload upload = !linux && profile.uploadMs > 0.0D ? new Upload(profile, random) : null;
        long timeout = 2 * oneWay + (linux ? 200_000_000L : 300_000_000L);
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[1 << 16];
            try {
                int r;
                while ((r = in.read(buf)) >= 0) {
                    long now = System.nanoTime();
                    Segment s = new Segment();
                    s.due = now + Math.max(0L, oneWay + jitter.at(now)) + (upload == null ? 0L : upload.at(now));
                    s.data = java.util.Arrays.copyOf(buf, r);
                    if (random.nextDouble() * 100.0D < profile.lossPercent) {
                        s.due += timeout;
                        s.resent = linux ? now + 7 * oneWay / 2 : 0L;
                        s.missing = linux ? 1 : 3;
                        stalls.incrementAndGet();
                    }
                    synchronized (queue) {
                        for (Segment lost : queue) {
                            // A lost read is not acknowledged, so it brings nothing forward.
                            if (s.missing == 0 && lost.missing > 0 && --lost.missing == 0) {
                                // There, the acknowledgement back, and the resent segment there again.
                                lost.due = Math.min(lost.due, Math.max(lost.resent, now + 3 * oneWay));
                            }
                        }
                        queue.addLast(s);
                        queue.notifyAll();
                    }
                }
            } catch (IOException ignored) {
                // closed
            }
            synchronized (queue) {
                queue.addLast(new Segment());
                queue.notifyAll();
            }
        }, "lag-" + dir + "-read-" + port);
        Thread writer = new Thread(() -> {
            try {
                while (true) {
                    Segment s;
                    long wait;
                    synchronized (queue) {
                        while ((s = queue.peekFirst()) == null) {
                            queue.wait();
                        }
                        if (s.data == null) {
                            break;
                        }
                        wait = s.due - System.nanoTime();
                        if (wait > 2_000_000L) {
                            queue.wait(wait / 1_000_000L - 1L); // a later read may bring the resend forward
                            continue;
                        }
                        queue.pollFirst();
                    }
                    while (wait > 0) {
                        LockSupport.parkNanos(wait);
                        wait = s.due - System.nanoTime();
                    }
                    out.write(s.data);
                    out.flush();
                }
            } catch (IOException | InterruptedException ignored) {
                // closed
            }
            closeQuietly(a);
            closeQuietly(b);
        }, "lag-" + dir + "-write-" + port);
        reader.setDaemon(true);
        writer.setDaemon(true);
        reader.start();
        writer.start();
    }

    public int stalls() {
        return stalls.get();
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            listener.close();
        } catch (IOException ignored) {
            // closing anyway
        }
        closeQuietly(client);
        closeQuietly(upstream);
    }
}
