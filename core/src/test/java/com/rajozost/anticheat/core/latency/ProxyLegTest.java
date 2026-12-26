package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProxyLegTest {

    private static final long MS = 1_000_000L;

    private final ProxyLeg leg = new ProxyLeg();

    private void sample(int peer, int rttMs) {
        leg.onSample(peer, rttMs < 0 ? -1 : rttMs * 1_000, 120 * MS);
    }

    private void assertLeg(long leastMs, long mostMs, long floorMs) {
        assertEquals(leastMs * MS, leg.leastNanos(floorMs * MS));
        assertEquals(mostMs * MS, leg.mostNanos(floorMs * MS));
    }

    @Test
    void withoutAProxyItIsTheWholeRoute() {
        assertLeg(120, 120, 120);
        sample(ConnectionEvents.PEER_PLAYER, 125);
        assertLeg(120, 120, 120);
        assertEquals(-1L, leg.proxyNanos());
    }

    @Test
    void behindAProxyItIsWhatTheWayThereLeaves() {
        sample(ConnectionEvents.PEER_PROXY, 80);
        assertEquals(80 * MS, leg.proxyNanos());
        assertLeg(40, 64, 120);
        // The kernel's bound is above the whole route: the player is next to the proxy.
        assertLeg(0, 14, 70);
        assertLeg(0, 0, 40);
        assertEquals(-MS, leg.leastNanos(-MS));
        assertEquals(-MS, leg.mostNanos(-MS));
    }

    /** The first packets are acknowledged at once, before the server knows whose machine that is. */
    @Test
    void theLowestBoundCountsHoweverEarlyItCame() {
        sample(ConnectionEvents.PEER_UNKNOWN, 50);
        assertLeg(120, 120, 120);
        sample(ConnectionEvents.PEER_PROXY, 90);
        assertLeg(70, 94, 120);
        sample(ConnectionEvents.PEER_PROXY, -1);
        assertLeg(70, 94, 120);
    }

    /** BungeeCord, or not Linux: a packet may be lost anywhere on the route. */
    @Test
    void anUnknownDistanceExcusesEveryLength() {
        sample(ConnectionEvents.PEER_UNKNOWN, 50);
        sample(ConnectionEvents.PEER_PROXY, -1);
        assertLeg(0, 120, 120);
        assertEquals(-1L, leg.proxyNanos());
    }
}
