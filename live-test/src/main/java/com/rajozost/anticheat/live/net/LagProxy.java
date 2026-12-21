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
 * together (the server flushes each packet, so usually one packet, sometimes a few).
 *
 * <p>The bot connects to {@link #port} instead of the server; the server sees a connection from 127.0.0.1 as before.
 * Seeded: the same seed gives the same delays per read.
 */
public final class LagProxy implements Closeable {

    /** A link: delay each way, jitter each way (uniform within +-), loss per read. */
    public static final class Profile {
        public final String name;
        public final int oneWayMs;
        public final int jitterMs;
        public final double lossPercent;

        public Profile(String name, int oneWayMs, int jitterMs, double lossPercent) {
            this.name = name;
            this.oneWayMs = oneWayMs;
            this.jitterMs = jitterMs;
            this.lossPercent = lossPercent;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s (%d ms RTT, +-%d ms jitter each way, %.0f %% loss)", name,
                    2 * oneWayMs, jitterMs, lossPercent);
        }
    }

    /** A lost segment waits at least the Linux minimum RTO (200 ms) for its retransmission. */
    static final int STALL_MIN_MS = 200;
    static final int STALL_MAX_MS = 400;

    public final int port;
    public final Profile profile;
    private final ServerSocket listener;
    private final int targetPort;
    private final long seed;
    private volatile boolean closed;
    private volatile Socket client;
    private volatile Socket upstream;
    /** Reads held for a loss, both directions (for the report). */
    private final AtomicInteger stalls = new AtomicInteger();

    public LagProxy(int targetPort, Profile profile, long seed) throws IOException {
        this.targetPort = targetPort;
        this.profile = profile;
        this.seed = seed;
        listener = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        Thread accept = new Thread(this::accept, "lag-accept-" + port);
        accept.setDaemon(true);
        accept.start();
    }

    /** One connection at a time (a bot that rejoins gets the next accept). */
    private void accept() {
        int n = 0;
        while (!closed) {
            try {
                Socket c = listener.accept();
                Socket u = new Socket();
                u.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), targetPort), 10_000);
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
        Random random = new Random(seed);
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[1 << 16];
            long lastDue = 0L;
            try {
                int r;
                while ((r = in.read(buf)) >= 0) {
                    long now = System.nanoTime();
                    double jitter = profile.jitterMs * (2.0D * random.nextDouble() - 1.0D);
                    long delayNanos = (long) ((profile.oneWayMs + jitter) * 1_000_000.0D);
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
