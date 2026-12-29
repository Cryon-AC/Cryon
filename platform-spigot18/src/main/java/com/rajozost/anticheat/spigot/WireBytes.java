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
 * ({@link TcpTable}) that says which transactions the other end has received. Counts the segments too: more than the
 * kernel lets be on their way at a time wait in the server's own socket, and an own transaction behind them is reported
 * ({@code ConnectionEvents.serverWindowFull}). A few additions per packet, no copy, no allocation. On the connection's
 * event loop, except {@link #sentBytes}.
 */
final class WireBytes extends ChannelOutboundHandlerAdapter {

    static final String NAME = "cryon-bytes";
    /** Transactions remembered: a power of two, over 6 s of the most that are written. */
    private static final int MARKS = 256;
    /** What fits in one segment (Ethernet, IPv4, timestamps). */
    private static final int SEGMENT_BYTES = 1_448;

    private final Channel channel;
    private final LatencyTracker latency;
    private final LongConsumer windowFull;
    private long written;
    /** {@link #written}, published once Netty has the bytes: what is not in its buffer is in the socket. */
    private volatile long passedOn;
    private long marked;
    private final long[] markBytes = new long[MARKS];
    private final long[] markNanos = new long[MARKS];
    private final long[] markSegments = new long[MARKS];
    private int marks;
    private int oldest;
    private long acknowledged;
    private long flushed;
    /** At most: the kernel puts together what is written while it waits. */
    private long segments;
    /**
     * What the last sample said: segments that may be on their way, or -1, and for how long each is. A loss since then
     * leaves less of it, so three quarters count as full: the answers are late from there on, and not below.
     */
    private long window = -1L;
    private long roundTrip;

    private WireBytes(Channel channel, LatencyTracker latency, LongConsumer windowFull) {
        this.channel = channel;
        this.latency = latency;
        this.windowFull = windowFull;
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
        if (written != flushed) {
            segments += 1L + (written - flushed) / SEGMENT_BYTES;
            flushed = written;
        }
    }

    private void mark(long nanos) {
        if (marks - oldest == MARKS) {
            oldest++;
        }
        if (window > 0L && 4L * onTheirWay(nanos) >= 3L * window) {
            windowFull.accept(nanos);
        }
        markBytes[marks & MARKS - 1] = written;
        markSegments[marks & MARKS - 1] = segments;
        markNanos[marks++ & MARKS - 1] = nanos;
    }

    /** At most this many segments are on their way or wait: those of the last round trip. O(transactions in it). */
    private long onTheirWay(long nanos) {
        int mark = marks - 1;
        while (mark > oldest && nanos - markNanos[mark & MARKS - 1] < roundTrip) {
            mark--;
        }
        return mark < oldest ? 0L : segments - markSegments[mark & MARKS - 1];
    }

    /** What the kernel said of the socket: how many segments may be on their way, and their round trip. Event loop. */
    void window(long segments, long roundTripNanos) {
        window = roundTripNanos < 0L ? -1L : segments;
        roundTrip = roundTripNanos;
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
    static WireBytes add(Channel channel, LatencyTracker latency, LongConsumer windowFull) {
        ChannelPipeline pipeline = channel.pipeline();
        if (!channel.isOpen() || pipeline.get(NAME) != null) {
            return null;
        }
        WireBytes wire = new WireBytes(channel, latency, windowFull);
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
