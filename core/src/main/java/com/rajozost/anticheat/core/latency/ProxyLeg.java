package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * The player's own part of the round trip when a proxy that ends its TCP connection stands in front of this server
 * (TCPShield, HAProxy, BungeeCord): the floor less the way to the proxy, which the kernel's round trip of the socket to
 * it bounds ({@link ConnectionEvents#socketSample}). A packet lost between the player and the proxy is sent again by one
 * of the two, so it costs a round trip of this leg, not of the whole line.
 *
 * <p>Without a proxy the leg is the whole floor. With one whose distance is not known it is anything up to that. One
 * per connection, written on its network thread; any thread may read it. O(1), no allocation.
 */
public final class ProxyLeg {

    /**
     * The lowest bound lies up to this far above the round trip: 10 ms of the kernel's column, 4 of its clock, jitter.
     * The others may lie 40 ms higher, because the proxy's acknowledgements wait for a packet to go with; those of a
     * connection's first packets and of bursts of full ones (chunks) do not.
     */
    static final long SLACK_NANOS = 24_000_000L;

    private volatile boolean proxy;
    /** A sample said that its round trip is the way to the proxy. */
    private volatile boolean measured;
    /** The lowest bound of the connection. */
    private volatile long lowest = Long.MAX_VALUE;
    private volatile long line = -1L;

    /** See {@link ConnectionEvents#socketSample}. {@code floor}: the whole round trip then, or -1. */
    public void onSample(int peer, int rttMicros, long floor) {
        line = floor;
        proxy = peer == ConnectionEvents.PEER_PROXY;
        if (rttMicros > 0) {
            // Kept before the peer is known too: the first ones are the closest.
            lowest = Math.min(lowest, rttMicros * 1_000L);
            measured |= proxy;
        }
    }

    /** An upper bound of the round trip to the proxy, or -1 without a proxy or a measurement. */
    public long proxyNanos() {
        return proxy && measured ? lowest : -1L;
    }

    /** The whole round trip at the last sample, or -1. */
    public long lineNanos() {
        return line;
    }

    /** The shortest round trip of the player's own leg when the whole one is {@code floor}; negative if that is. */
    public long leastNanos(long floor) {
        if (!proxy || floor < 0L) {
            return floor;
        }
        return measured ? Math.max(0L, floor - lowest) : 0L;
    }

    /** The longest one. */
    public long mostNanos(long floor) {
        if (!proxy || !measured || floor < 0L) {
            return floor;
        }
        return floor - Math.min(floor, Math.max(0L, lowest - SLACK_NANOS));
    }
}
