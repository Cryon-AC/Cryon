package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.spigot.PeerGuard.Verdict;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetRouteTest {

    private final InetAddress player = address("203.0.113.7");
    private final InetAddress edge = address("198.51.100.20");
    private final InetAddress local = address("172.17.0.1");

    private static InetAddress address(String ip) {
        try {
            return InetAddress.getByName(ip);
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aForwardedAddressIsAProxyWhoseDistanceTheSocketShows() {
        NetRoute route = NetRoute.of(false, edge, player, Verdict.OWN, false, false);
        assertEquals(NetRoute.FORWARDED, route);
        assertEquals(ConnectionEvents.PEER_PROXY, route.peer);
        assertTrue(route.measuresProxy());
        // Also when the edge's address is translated on the host, and when nothing reads the kernel (Windows).
        assertEquals(NetRoute.FORWARDED, NetRoute.of(false, local, player, Verdict.RESERVED, false, false));
        assertEquals(NetRoute.FORWARDED, NetRoute.of(false, edge, player, null, false, false));
    }

    @Test
    void aSocketTheKernelDoesNotHaveIsAProxys() {
        assertEquals(NetRoute.REWRITTEN, NetRoute.of(false, player, player, Verdict.OWN, true, false));
        assertFalse(NetRoute.REWRITTEN.measuresProxy());
    }

    @Test
    void bungeeCordIsAProxyOfUnknownDistance() {
        NetRoute route = NetRoute.of(true, local, player, null, false, false);
        assertEquals(NetRoute.BUNGEE, route);
        assertEquals(ConnectionEvents.PEER_PROXY, route.peer);
        assertFalse(route.measuresProxy());
    }

    @Test
    void onlyAnAddressOfTheirOwnIsThePlayers() {
        assertEquals(NetRoute.DIRECT, NetRoute.of(false, player, player, Verdict.OWN, false, false));
        for (Verdict verdict : Verdict.values()) {
            NetRoute route = NetRoute.of(false, player, player, verdict, false, false);
            assertEquals(verdict == Verdict.OWN, route.peer == ConnectionEvents.PEER_PLAYER, verdict.toString());
            assertFalse(route.measuresProxy(), verdict.toString());
        }
        assertEquals(NetRoute.UNCONFIRMED, NetRoute.of(false, player, player, null, false, false));
        assertEquals(NetRoute.RESERVED, NetRoute.of(false, local, local, null, false, false));
    }

    @Test
    void aSharedAddressIsThePlayersOnceTheConnectionShowsIt() {
        NetRoute route = NetRoute.of(false, player, player, Verdict.HOUSEHOLD, false, true);
        assertEquals(NetRoute.SHOWN, route);
        assertEquals(ConnectionEvents.PEER_PLAYER, route.peer);
        // Nothing a connection shows makes up for a crowd, a private address or a server that is not known to be direct.
        for (Verdict verdict : new Verdict[] {Verdict.SHARED, Verdict.RESERVED, Verdict.UNCONFIRMED}) {
            assertFalse(NetRoute.of(false, player, player, verdict, false, true).peer == ConnectionEvents.PEER_PLAYER,
                    verdict.toString());
        }
        assertEquals(NetRoute.FORWARDED, NetRoute.of(false, edge, player, Verdict.HOUSEHOLD, false, true));
        assertEquals(NetRoute.REWRITTEN, NetRoute.of(false, player, player, Verdict.HOUSEHOLD, true, true));
    }

    @Test
    void nobodyIsAssessedBeforeTheJoin() {
        assertEquals(NetRoute.NOT_ASSESSED, NetRoute.of(false, edge, null, Verdict.OWN, false, false));
        assertEquals(NetRoute.NOT_ASSESSED, NetRoute.of(false, null, player, null, false, false));
        assertEquals(ConnectionEvents.PEER_UNKNOWN, NetRoute.NOT_ASSESSED.peer);
    }
}
