package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;
import io.netty.channel.Channel;

import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/** One player's TCP socket: what was written to it and its row in the kernel's table. */
final class PlayerSocket {

    private static final int MISSES = 3;

    private final Session session;
    private final Channel channel;
    final TcpTable.Row row;
    /** Reads of the kernel's table without this socket, before the first one with it; negative after that. */
    private volatile int misses;
    /** Set on the event loop once the bytes are counted. */
    private volatile WireBytes wire;
    final OwnMachine machine = new OwnMachine();

    // The sampler's thread only.
    long sampledNanos = Stamps.NEVER;
    int samples;
    /** The last sample was read while an answer was late: one more follows once it has come. */
    boolean late;
    long sentBytes;

    private PlayerSocket(Session session, Channel channel, InetSocketAddress own, InetSocketAddress peer) {
        this.session = session;
        this.channel = channel;
        this.row = new TcpTable.Row(own, peer);
    }

    /** Follows the connection's bytes from now on. */
    static void install(Session session) {
        Object channel = session.user().getChannel();
        if (!(channel instanceof Channel)) {
            return;
        }
        Channel ch = (Channel) channel;
        SocketAddress own = ch.localAddress();
        SocketAddress peer = ch.remoteAddress();
        if (!resolved(own) || !resolved(peer)) {
            return;
        }
        PlayerSocket socket = new PlayerSocket(session, ch, (InetSocketAddress) own, (InetSocketAddress) peer);
        session.socket = socket;
        socket.onEventLoop(() -> socket.wire = WireBytes.add(ch, session.context().latency(),
                nanos -> session.sink().serverTransactionWaits(nanos)));
    }

    private static boolean resolved(SocketAddress address) {
        return address instanceof InetSocketAddress && ((InetSocketAddress) address).getAddress() != null;
    }

    /** The plugin disables. */
    static void remove(Session session) {
        PlayerSocket socket = session.socket;
        if (socket != null) {
            session.socket = null;
            socket.onEventLoop(() -> {
                WireBytes wire = socket.wire;
                if (wire != null) {
                    socket.wire = null;
                    wire.remove();
                }
            });
        }
    }

    private void onEventLoop(Runnable task) {
        try {
            channel.eventLoop().execute(task);
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops): the connection goes with it.
        }
    }

    boolean counted() {
        return wire != null && channel.isOpen();
    }

    /** The kernel's table was read and has no connection to this address. Any thread. */
    boolean missing() {
        return misses >= MISSES;
    }

    LatencyTracker latency() {
        return session.context().latency();
    }

    /** After the table is read, by its thread. */
    void afterRead() {
        int before = misses;
        if (row.queuedBytes >= 0L) {
            misses = -1;
        } else if (before >= 0) {
            misses = before + 1;
        }
    }

    /** Before the table is read. */
    void beforeRead() {
        WireBytes w = wire;
        sentBytes = w == null ? 0L : w.sentBytes();
    }

    /** Hands a sample to the connection's network thread. {@code acknowledged}: bytes, or -1 if the row was not read. */
    void report(long readNanos, long acknowledged, long inOrderSince, int rttMicros, int queuedBytes) {
        long window = acknowledged < 0L ? -1L : row.window;
        NetRoute route = session.route();
        int rtt = route.peer != ConnectionEvents.PEER_PROXY || route.measuresProxy() ? rttMicros : -1;
        onEventLoop(() -> {
            WireBytes w = wire;
            if (w != null && acknowledged >= 0L) {
                w.window(window, rttMicros * 1_000L);
            }
            long written = w == null || acknowledged < 0L ? Stamps.NEVER : w.writtenNanos(acknowledged);
            machine.onSample(readNanos, written, rttMicros, session.context().socket().fastestNanos());
            try {
                session.sink().socketSample(System.nanoTime(), readNanos, route.peer, written, inOrderSince, rtt,
                        queuedBytes);
            } catch (UncheckedIOException e) {
                // A running /ac trace could not be written (a full or broken disk): close it instead of throwing on
                // every sample. Nothing else on the sample path writes to disk.
                session.recorders.traceWriteFailed(e);
            }
        });
    }
}
