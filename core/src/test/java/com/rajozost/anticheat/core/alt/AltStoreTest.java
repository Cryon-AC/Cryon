package com.rajozost.anticheat.core.alt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AltStoreTest {

    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes();
    private static final byte[] HOME = {(byte) 192, (byte) 168, 1, 20};
    private static final byte[] NEIGHBOUR = {(byte) 192, (byte) 168, 1, 77};
    private static final byte[] ELSEWHERE = {10, 0, 0, 1};

    /** A sensitivity-87 % player on 1.8.9 vanilla with Danish settings. */
    private static AltRecord player(String name, byte[] address, float step, AddressHasher h) {
        AltRecord r = new AltRecord(UUID.nameUUIDFromBytes(name.getBytes()));
        r.name = name;
        r.lastMillis = 1000L;
        r.addAddress(h.ip(address), h.subnet(address));
        r.brand = "vanilla";
        r.protocol = 47;
        r.locale = "da_dk";
        r.viewDistance = 8;
        r.chat = 1;
        r.skin = 0x7F;
        r.step = step;
        r.pingMillis = 23;
        return r;
    }

    @Test
    void hashesHideTheAddressButMatchItAndItsNetwork() {
        AddressHasher h = new AddressHasher(KEY);
        assertEquals(h.ip(HOME), h.ip(HOME.clone()));
        assertNotEquals(h.ip(HOME), h.ip(NEIGHBOUR));
        assertEquals(h.subnet(HOME), h.subnet(NEIGHBOUR));
        assertNotEquals(h.subnet(HOME), h.subnet(ELSEWHERE));
        assertNotEquals(h.ip(HOME), new AddressHasher("another-key-of-sixteen+".getBytes()).ip(HOME));
        assertEquals(0L, h.ip(null));
    }

    @Test
    void sameHomeAndMouseIsAStrongMatch() {
        AddressHasher h = new AddressHasher(KEY);
        AltRecord banned = player("Cheater", HOME, 0.1123F, h);
        AltRecord alt = player("FreshAlt", HOME, 0.1124F, h);
        long c = AltMatcher.compare(alt, banned);
        int mask = AltMatcher.mask(c);
        assertTrue((mask & AltMatcher.IP) != 0);
        assertTrue((mask & AltMatcher.SENSITIVITY) != 0);
        assertTrue(AltMatcher.score(c) >= 85, "score " + AltMatcher.score(c));
        assertTrue(AltMatcher.reasons(mask, alt).contains("samme IP"));
    }

    @Test
    void neighbourWithAnotherMouseAndLanguageIsNoMatch() {
        AddressHasher h = new AddressHasher(KEY);
        AltRecord banned = player("Cheater", HOME, 0.1123F, h);
        AltRecord other = player("Neighbour", NEIGHBOUR, 0.30F, h);
        other.locale = "en_us";
        other.pingMillis = 60;
        assertTrue(AltMatcher.score(AltMatcher.compare(other, banned)) < 30);
    }

    @Test
    void sensitivityOfStepMatchesTheOptionsScreen() {
        assertEquals(100.0D, AltRecord.sensitivityPercent(0.15D), 1e-9);
        assertEquals(0.0D, AltRecord.sensitivityPercent(0.15D * 0.008D * 8.0D), 1e-9);
        assertTrue(Double.isNaN(AltRecord.sensitivityPercent(0.0D)));
    }

    @Test
    void storeFindsBannedMatchesAndSurvivesARestart(@TempDir File dir) throws Exception {
        AddressHasher h = new AddressHasher(KEY);
        File file = new File(dir, "alts.dat");
        AltStore store = new AltStore(file);
        store.upsert(player("Cheater", HOME, 0.1123F, h));
        store.upsert(player("Bystander", ELSEWHERE, 0.30F, h));
        UUID cheater = UUID.nameUUIDFromBytes("Cheater".getBytes());
        assertTrue(store.markBanned(cheater, "Cheater", "ReachA", 2000L));
        assertFalse(store.markBanned(cheater, "Cheater", "ReachA", 2001L));
        store.save();

        AltStore again = new AltStore(file);
        assertEquals(2, again.load());
        assertEquals(1, again.bannedCount());
        AltRecord alt = again.upsert(player("FreshAlt", HOME, 0.1123F, h));
        List<AltStore.Match> hits = again.matches(alt, true, false, 60, 5);
        assertEquals(1, hits.size());
        assertEquals("Cheater", hits.get(0).other.name);
        assertEquals("ReachA", hits.get(0).other.banReason);
        // From the banned side: the unbanned accounts like it.
        List<AltStore.Match> alts = again.matches(again.find("cheater"), false, true, 60, 5);
        assertEquals(1, alts.size());
        assertEquals("FreshAlt", alts.get(0).other.name);
        assertNotNull(again.find(cheater.toString()));
    }

    @Test
    void ipBansAndPurgeAndAddressHistory() {
        AddressHasher h = new AddressHasher(KEY);
        AltStore store = new AltStore(new File("unused"));
        AltRecord r = store.upsert(player("Roamer", HOME, 0.2F, h));
        AltRecord moved = player("Roamer", ELSEWHERE, 0.2F, h);
        moved.lastMillis = 5000L;
        store.upsert(moved);
        assertEquals(h.ip(ELSEWHERE), r.ips[0]);
        assertEquals(h.ip(HOME), r.ips[1]);
        store.setBannedIps(Collections.singleton(h.ip(HOME)));
        assertTrue(store.ipBanned(r));
        assertEquals(0, store.purge(4000L, 0L));
        assertEquals(1, store.purge(6000L, 0L));
        assertEquals(0, store.size());
    }

    @Test
    void aSharedAddressLinksNobody() {
        AddressHasher h = new AddressHasher(KEY);
        AltStore store = new AltStore(new File("unused"));
        UUID cheater = UUID.nameUUIDFromBytes("Cheater".getBytes());
        store.upsert(player("Cheater", HOME, 0.11F, h));
        store.markBanned(cheater, "Cheater", "ReachA", 1L);
        AltRecord alt = store.upsert(player("Alt", HOME, 0.31F, h));
        alt.locale = "en_us";
        assertEquals(1, store.matches(alt, true, false, 30, 5).size());
        // A proxy without IP forwarding: everybody shares one address.
        for (int i = 0; i < AltStore.MAX_IP_ACCOUNTS; i++) {
            store.upsert(player("Visitor" + i, HOME, 0.5F, h));
        }
        assertTrue(store.crowded(h.ip(HOME)));
        assertEquals(0, store.matches(alt, true, false, 30, 5).size());
    }
}
