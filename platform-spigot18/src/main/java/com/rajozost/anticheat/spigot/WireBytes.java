package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;

import java.util.function.LongConsumer;

/**
 * Counts the bytes written to one connection, last in its pipeline (compressed and encrypted, as they go out), and
 * remembers how many had gone when each own transaction was written. With the bytes the socket still has queued
 * ({@link TcpTable}) that says which transactions the other end has received. Counts the segments too, and when each of
 * them leaves: more than the kernel lets be on their way at a time wait in the server's own socket. An own transaction
 * that waits longer than the one before it is reported ({@code ConnectionEvents.serverTransactionWaits}). A few additions
 * per packet, no copy, no allocation. On the connection's event loop, except {@link #sentBytes}.
 */
final class WireBytes extends ChannelOutboundHandlerAdapter {

    static final String NAME = "cryon-bytes";
    /** Transactions remembered: a power of two, over 6 s of the most that are written. */
    private static final int MARKS = 256;
    /** What fits in one segment (Ethernet, IPv4, timestamps). */
    private static final int SEGMENT_BYTES = 1_448;
    /** Segments remembered: a power of two. A larger window never fills. */
    private static final int SEGMENTS = 256;
    /** The window may have shrunk since the sample. */
    private static final int WINDOW_PERCENT = 90;
    /** An own transaction that waits this much longer than the one before it is reported. */
    private static final long LATER_NANOS = 5_000_000L;

    private final Channel channel;
    private final LatencyTracker latency;
    private final LongConsumer waits;
    private long written;
    /** {@link #written}, published once Netty has the bytes: what is not in its buffer is in the socket. */
    private volatile long passedOn;
    private long marked;
    private final long[] markBytes = new long[MARKS];
    private final long[] markNanos = new long[MARKS];
    private int marks;
    private int oldest;
    private long acknowledged;
    private long flushed;
    /** At most: the kernel puts together what is written while it waits. */
    private long segments;
    /** When each of the last ones left the server, as far as the last sample tells, and the newest. */
    private final long[] left = new long[SEGMENTS];
    private long lastLeft = Long.MIN_VALUE;
    /** What the last sample said: segments that may be on their way, or -1, and for how long each is. */
    private long window = -1L;
    private long roundTrip;
    /** How long the last own transaction waited. */
    private long lastWait;

    private WireBytes(Channel channel, LatencyTracker latency, LongConsumer waits) {
        this.channel = channel;
        this.latency = latency;
        this.waits = waits;
        this.marked = latency.sentSequence();
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        // Anything but a buffer counts as nothing, which can only make the other end seem to have received less.
        int bytes = msg instanceof ByteBuf ? ((ByteBuf) msg).readableBytes() : 0;
        ctx.write(msg, promise);
        written += bytes;
        long sequence = latency.sentSequence();
        if (sequence != marked) {
            marked = sequence;
            mark(latency.lastSentNanos());
        }
        passedOn = written;
    }

    @Override
    public void flush(ChannelHandlerContext ctx) throws Exception {
        ctx.flush();
        if (written == flushed) {
            return;
        }
        long now = System.nanoTime();
        for (long n = Math.min((written - flushed) / SEGMENT_BYTES, SEGMENTS); n >= 0L; n--) {
            lastLeft = leaves(now);
            left[(int) segments++ & SEGMENTS - 1] = lastLeft;
        }
        flushed = written;
    }

    private void mark(long nanos) {
        if (marks - oldest == MARKS) {
            oldest++;
        }
        long wait = leaves(nanos) - nanos;
        if (wait - lastWait >= LATER_NANOS) {
            waits.accept(nanos);
        }
        lastWait = wait;
        markBytes[marks & MARKS - 1] = written;
        markNanos[marks++ & MARKS - 1] = nanos;
    }

    /** When a segment written now leaves the server: the one a window before it must be acknowledged first. */
    private long leaves(long now) {
        long at = Math.max(now, lastLeft);
        if (window > 0L && window <= SEGMENTS && segments >= window) {
            at = Math.max(at, left[(int) (segments - window) & SEGMENTS - 1] + roundTrip);
        }
        return Math.min(at, now + roundTrip);
    }

    /** What the kernel said of the socket: how many segments may be on their way, and their round trip. Event loop. */
    void window(long segments, long roundTripNanos) {
        boolean known = segments > 0L && roundTripNanos >= 0L;
        window = known ? Math.max(1L, segments * WINDOW_PERCENT / 100L) : -1L;
        roundTrip = known ? roundTripNanos : 0L;
    }

    /** At least this many bytes have been given to the socket. Any thread. */
    long sentBytes() {
        long passed = passedOn;
        ChannelOutboundBuffer pending = channel.unsafe().outboundBuffer();
        return pending == null ? 0L : passed - pending.totalPendingWriteBytes();
    }

    /**
     * The other end has the first {@code bytes} bytes: when the last own transaction it has was written, or
     * {@link Stamps#NEVER}. Event loop.
     */
    long writtenNanos(long bytes) {
        // Netty counts a large packet as unsent until all of it is: never less than was known before.
        acknowledged = Math.max(acknowledged, bytes);
        while (marks - oldest > 1 && markBytes[oldest + 1 & MARKS - 1] <= acknowledged) {
            oldest++;
        }
        return marks == oldest || markBytes[oldest & MARKS - 1] > acknowledged ? Stamps.NEVER
                : markNanos[oldest & MARKS - 1];
    }

    /** Event loop: starts counting, or returns null when the connection closed or is counted already. */
    static WireBytes add(Channel channel, LatencyTracker latency, LongConsumer waits) {
        ChannelPipeline pipeline = channel.pipeline();
        if (!channel.isOpen() || pipeline.get(NAME) != null) {
            return null;
        }
        WireBytes wire = new WireBytes(channel, latency, waits);
        pipeline.addFirst(NAME, wire);
        return wire;
    }

    /** Event loop. */
    void remove() {
        if (channel.pipeline().get(NAME) == this) {
            channel.pipeline().remove(this);
        }
    }
}
