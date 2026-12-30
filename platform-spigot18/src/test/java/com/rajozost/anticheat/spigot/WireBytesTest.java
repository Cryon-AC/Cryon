package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A real connection on Netty 4.0.23, the version the 1.8.8 server bundles, and the kernel's own table. */
@EnabledOnOs(OS.LINUX)
class WireBytesTest {

    private final NioEventLoopGroup group = new NioEventLoopGroup(1);
    private final LatencyTracker latency = new LatencyTracker();
    private Socket client;
    private Channel server;
    private WireBytes wire;
    private TcpTable table;
    private TcpTable.Row row;
    private short id;
    private final List<Long> waited = new CopyOnWriteArrayList<>();

    @BeforeEach
    void connect() throws Exception {
        CompletableFuture<Channel> accepted = new CompletableFuture<>();
        Channel listener = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        ch.pipeline().addLast(new ChannelInboundHandlerAdapter());
                        accepted.complete(ch);
                    }
                }).bind(InetAddress.getLoopbackAddress(), 0).sync().channel();
        client = new Socket();
        client.setReceiveBufferSize(4_096);
        client.connect(listener.localAddress());
        server = accepted.get(5, TimeUnit.SECONDS);
        wire = server.eventLoop().submit(() -> WireBytes.add(server, latency, waited::add)).get();
        table = new TcpTable(TcpTable.FILES);
        row = new TcpTable.Row((InetSocketAddress) server.localAddress(),
                (InetSocketAddress) server.remoteAddress());
    }

    @AfterEach
    void close() throws Exception {
        table.close();
        client.close();
        group.shutdownGracefully(0L, 1L, TimeUnit.SECONDS);
    }

    /** Writes an own transaction of three bytes, stamped {@code nanos}, and {@code more} bytes after it. */
    private void transaction(long nanos, int more) throws Exception {
        server.eventLoop().submit(() -> {
            latency.onTransactionSent(--id, nanos);
            server.write(Unpooled.wrappedBuffer(new byte[3]));
            ByteBuf rest = Unpooled.wrappedBuffer(new byte[more]);
            server.writeAndFlush(rest);
        }).get();
    }

    /** What {@link SocketSampler} reports: when the last acknowledged transaction was written. */
    private long acknowledged() throws Exception {
        long sent = wire.sentBytes();
        table.read(Collections.singletonList(row));
        assertTrue(row.queuedBytes >= 0, "the connection is in the table");
        assertTrue(row.rtoTicks >= 20, "RTO " + row.rtoTicks);
        assertTrue(row.window >= 1, "window " + row.window);
        long bytes = Math.max(0L, sent - row.queuedBytes);
        return server.eventLoop().submit(() -> wire.writtenNanos(bytes)).get();
    }

    private void awaitAcknowledged(long nanos) throws Exception {
        long give = System.nanoTime() + 5_000_000_000L;
        long at;
        while ((at = acknowledged()) != nanos && System.nanoTime() - give < 0) {
            Thread.sleep(5);
        }
        assertEquals(nanos, at);
    }

    @Test
    void whatTheOtherMachineHasIsKnownWhetherItsProgramReadsOrNot() throws Exception {
        assertEquals(Stamps.NEVER, acknowledged());
        transaction(100, 0);
        transaction(200, 500);
        // The client's program has read nothing; its machine has both.
        awaitAcknowledged(200);
        // More than its machine takes: the rest waits in this one, in the socket and in Netty.
        transaction(300, 8_000_000);
        transaction(400, 10);
        Thread.sleep(50);
        long at = acknowledged();
        assertTrue(at == 200 || at == 300, "acknowledged " + at + " of 400");
        byte[] read = new byte[65_536];
        for (int left = 4 * 3 + 500 + 8_000_000 + 10; left > 0; ) {
            left -= client.getInputStream().read(read);
        }
        awaitAcknowledged(400);
    }

    /** So long that nothing is acknowledged while a test runs. */
    private static final long ROUND_TRIP = 10_000_000_000L;

    private void window(long segments) throws Exception {
        server.eventLoop().submit(() -> wire.window(segments, ROUND_TRIP)).get();
    }

    /** The kernel lets 40 segments be on their way, nine of ten count: from the 37th on they wait. */
    @Test
    void aTransactionThatWaitsLongerThanTheOneBeforeIsReported() throws Exception {
        for (int i = 0; i < 20; i++) {
            transaction(System.nanoTime(), 0);
        }
        assertEquals(Collections.emptyList(), waited, "nothing is known of the window yet");
        window(40);
        for (int i = 0; i < 16; i++) {
            transaction(System.nanoTime(), 0);
        }
        assertEquals(Collections.emptyList(), waited, "36 of 36");
        long first = System.nanoTime();
        transaction(first, 0);
        assertEquals(Collections.singletonList(first), waited);
    }

    @Test
    void onlyTheFirstTransactionBehindALargePacketIsReported() throws Exception {
        window(100);
        transaction(System.nanoTime(), 100 * 1_448);
        assertEquals(Collections.emptyList(), waited, "nothing was on its way before it");
        long behind = System.nanoTime();
        transaction(behind, 0);
        // The segments that must be acknowledged first left together, so these leave together too.
        transaction(System.nanoTime(), 0);
        transaction(System.nanoTime(), 0);
        assertEquals(Collections.singletonList(behind), waited);
    }

    @Test
    void oneCounterPerConnectionAndOldTransactionsAreForgotten() throws Exception {
        assertNull(server.eventLoop().submit(() -> WireBytes.add(server, latency, waited::add)).get());
        byte[] read = new byte[4];
        for (int i = 1; i <= 1_000; i++) {
            transaction(i, 1);
            // Its small buffer must not be what the last ones wait for.
            new DataInputStream(client.getInputStream()).readFully(read);
        }
        awaitAcknowledged(1_000);
        server.eventLoop().submit(() -> wire.remove()).get();
        assertNull(server.pipeline().get(WireBytes.NAME));
    }
}
