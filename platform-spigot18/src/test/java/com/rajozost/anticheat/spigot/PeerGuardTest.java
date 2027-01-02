package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PeerGuardTest {

    private static InetAddress ip(String s) throws UnknownHostException {
        return InetAddress.getByName(s);
    }

    @Test
    void privateAndLocalAddressesAreNeverAPlayersOwn() throws UnknownHostException {
        for (String a : new String[]{"127.0.0.1", "10.1.2.3", "172.20.0.5", "192.168.1.9", "100.64.0.1",
                "100.127.255.1", "169.254.3.4", "0.0.0.0", "::1", "fd12::1", "fe80::1", "::ffff:10.0.0.1"}) {
            assertTrue(PeerGuard.reserved(ip(a)), a);
        }
        for (String a : new String[]{"203.0.113.7", "100.128.0.1", "172.32.0.1", "8.8.8.8", "2001:db8::1"}) {
            assertFalse(PeerGuard.reserved(ip(a)), a);
        }
    }

    private static PeerGuard confirmed() {
        return new PeerGuard(java.util.Arrays.asList("00112233445566778899aabbccddeeff", "direct"));
    }

    @Test
    void nobodyIsJudgedUntilTwoPlayersAreOnlineFromTheirOwnAddresses() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(null);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        long s = 1_000_000_000L;
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("203.0.113.7"), a, 0L));
        // The same player again, and a second player only long after: still unproven.
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("203.0.113.7"), a, 5 * s));
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("198.51.100.9"), b, 60 * s));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("203.0.113.7"), a, 65 * s));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("198.51.100.9"), b, 65 * s));
        assertTrue(guard.confirmed());
        assertTrue(new PeerGuard(guard.save()).confirmed(), "remembered across restarts");
    }

    @Test
    void twoAccountsBehindOneProxyNeverConfirm() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(null);
        for (int i = 0; i < 10; i++) {
            guard.judge(ip("203.0.113.7"), UUID.randomUUID(), i);
        }
        assertFalse(guard.confirmed());
    }

    @Test
    void aSecondAccountMarksTheAddressSharedAndItIsRemembered() throws UnknownHostException {
        PeerGuard guard = confirmed();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("203.0.113.7"), a, 0L));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("203.0.113.7"), a, 0L));
        assertEquals(PeerGuard.Verdict.HOUSEHOLD, guard.judge(ip("203.0.113.7"), b, 0L));
        assertEquals(PeerGuard.Verdict.HOUSEHOLD, guard.judge(ip("203.0.113.7"), a, 0L));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("198.51.100.9"), a, 0L));
        assertTrue(guard.takeDirty());

        List<String> saved = guard.save();
        assertEquals(3, saved.size());
        for (String line : saved) {
            assertFalse(line.contains("203") && line.contains("."), "no address in the file");
        }
        PeerGuard restarted = new PeerGuard(saved);
        assertEquals(PeerGuard.Verdict.HOUSEHOLD, restarted.judge(ip("203.0.113.7"), UUID.randomUUID(), 0L));
        assertEquals(PeerGuard.Verdict.OWN, restarted.judge(ip("198.51.100.9"), a, 0L));
        assertFalse(restarted.takeDirty());
    }

    @Test
    void aCrowdOnOneAddressIsNeverJudgedAndItIsRemembered() throws UnknownHostException {
        PeerGuard guard = confirmed();
        for (int k = 1; k <= PeerGuard.HOUSEHOLD_ACCOUNTS; k++) {
            assertEquals(k == 1 ? PeerGuard.Verdict.OWN : PeerGuard.Verdict.HOUSEHOLD,
                    guard.judge(ip("203.0.113.7"), new UUID(0, k), 0L), k + " accounts");
        }
        guard.takeDirty();
        assertEquals(PeerGuard.Verdict.SHARED, guard.judge(ip("203.0.113.7"), new UUID(0, 9), 0L));
        assertEquals(PeerGuard.Verdict.SHARED, guard.judge(ip("203.0.113.7"), new UUID(0, 1), 0L));
        assertTrue(guard.takeDirty());
        PeerGuard restarted = new PeerGuard(guard.save());
        assertEquals(1, restarted.sharedCount());
        assertEquals(PeerGuard.Verdict.SHARED, restarted.judge(ip("203.0.113.7"), new UUID(0, 1), 0L));
    }

    @Test
    void severalAccountsOnAnUnprovenServerAreNoHousehold() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(null);
        guard.judge(ip("203.0.113.7"), new UUID(0, 1), 0L);
        assertEquals(PeerGuard.Verdict.SHARED, guard.judge(ip("203.0.113.7"), new UUID(0, 2), 0L));
    }

    /** All who are online from an address are added before the first is judged, as {@link TcpQueueProbe} does. */
    @Test
    void everyoneOnOneAddressGetsTheSameVerdictAtOnce() throws UnknownHostException {
        for (int accounts = 2; accounts <= PeerGuard.HOUSEHOLD_ACCOUNTS + 2; accounts++) {
            PeerGuard.Verdict same = accounts > PeerGuard.HOUSEHOLD_ACCOUNTS ? PeerGuard.Verdict.SHARED
                    : PeerGuard.Verdict.HOUSEHOLD;
            for (int first = 0; first < accounts; first++) {
                PeerGuard guard = confirmed();
                for (int k = 0; k < accounts; k++) {
                    guard.add(ip("203.0.113.7"), new UUID(0, (first + k) % accounts));
                }
                for (int k = 0; k < accounts; k++) {
                    assertEquals(same, guard.judge(ip("203.0.113.7"), new UUID(0, (first + k) % accounts), 0L),
                            accounts + " accounts, number " + k + " from " + first);
                }
            }
        }
    }

    @Test
    void addingAPlayerProvesNothingAndReservedAddressesStayReserved() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(null);
        guard.add(ip("203.0.113.7"), new UUID(0, 1));
        guard.add(ip("198.51.100.9"), new UUID(0, 2));
        guard.add(ip("10.0.0.1"), new UUID(0, 3));
        assertFalse(guard.confirmed());
        assertEquals(0, guard.sharedCount());
        assertEquals(PeerGuard.Verdict.RESERVED, guard.judge(ip("10.0.0.1"), new UUID(0, 3), 0L));
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("203.0.113.7"), new UUID(0, 1), 0L));
    }

    @Test
    void aBrokenFileStartsFresh() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(java.util.Arrays.asList("not hex", "abc"));
        assertEquals(0, guard.sharedCount());
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("203.0.113.7"), UUID.randomUUID(), 0L));
    }

    @Test
    void localTestJudgesPrivateAddressesWithoutProofAndRemembersNothing() throws UnknownHostException {
        PeerGuard guard = new PeerGuard(null);
        List<String> before = guard.save();
        guard.takeDirty();
        guard.setTestLocal(true);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("172.20.0.5"), a, 0L));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("127.0.0.1"), b, 0L));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("172.20.0.5"), b, 0L), "two accounts on one test IP");
        guard.add(ip("203.0.113.7"), new UUID(0, 1));
        guard.add(ip("203.0.113.7"), new UUID(0, 2));
        assertEquals(PeerGuard.Verdict.OWN, guard.judge(ip("203.0.113.7"), a, 0L));
        assertFalse(guard.takeDirty());
        assertEquals(before, guard.save());
        guard.setTestLocal(false);
        assertEquals(PeerGuard.Verdict.RESERVED, guard.judge(ip("172.20.0.5"), a, 0L));
        assertEquals(PeerGuard.Verdict.UNCONFIRMED, guard.judge(ip("203.0.113.7"), a, 0L));
    }
}
