package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PseudonymsTest {

    private static final UUID ALICE = new UUID(1, 1);
    private static final UUID BOB = new UUID(2, 2);

    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes();
    private static final UUID VIEWER = new UUID(3, 3);

    private final Map<String, UUID> online = new HashMap<>();

    PseudonymsTest() {
        online.put("Alice", ALICE);
        online.put("Bob", BOB);
        online.put("Viewer", new UUID(3, 3));
    }

    private static Pseudonyms viewer() {
        return new Pseudonyms(KEY, VIEWER);
    }

    @Test
    void stableValidAndUniquePerViewer() {
        Pseudonyms p = viewer();
        Set<String> seen = new HashSet<>();
        Set<String> prefixes = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String name = p.of(new UUID(10, i), n -> false);
            assertTrue(name.matches("[A-Za-z][A-Za-z0-9]{7,11}"), name);
            assertTrue(seen.add(name), "duplicate " + name);
            prefixes.add(name.substring(0, 3));
        }
        assertTrue(prefixes.size() > 1500, "names share no common prefix");
        String alice = p.of(ALICE, n -> false);
        assertEquals(alice, p.of(ALICE, n -> false));
        assertEquals(alice, p.get(ALICE));
        assertNull(p.get(BOB));
    }

    @Test
    void sameViewerSeesTheSameNameAfterRejoinAndRestart() {
        // A new Pseudonyms is a new connection (or a restarted server with the same key file).
        assertEquals(viewer().of(ALICE, n -> false), viewer().of(ALICE, n -> false));
        assertNotEquals(viewer().of(ALICE, n -> false), viewer().of(BOB, n -> false));
    }

    @Test
    void differentViewersAndKeysSeeDifferentPseudonyms() {
        String a = viewer().of(ALICE, n -> false);
        assertNotEquals(a, new Pseudonyms(KEY, new UUID(4, 4)).of(ALICE, n -> false));
        byte[] other = KEY.clone();
        other[0] ^= 1;
        assertNotEquals(a, new Pseudonyms(other, VIEWER).of(ALICE, n -> false));
    }

    @Test
    void neverAssignsANameThatIsTakenOrAlreadyUsed() {
        Pseudonyms probe = viewer();
        String first = probe.candidate(ALICE, 0);
        String second = probe.candidate(ALICE, 1);
        Pseudonyms p = viewer();
        assertEquals(second, p.of(ALICE, first::equals), "a taken candidate moves on to the next");
        Map<String, UUID> crowded = new HashMap<>(online);
        crowded.put(viewer().candidate(BOB, 0), new UUID(9, 9)); // a real player happens to have the name
        String spoofed = viewer().name("Bob", "Viewer", crowded::get);
        assertEquals(viewer().candidate(BOB, 1), spoofed);
    }

    @Test
    void rejectsShortKeys() {
        assertThrows(IllegalArgumentException.class, () -> new Pseudonyms(new byte[8], VIEWER));
    }

    @Test
    void scoreboardNamesMapOnlyOtherOnlinePlayers() {
        Pseudonyms p = viewer();
        String viewer = "Viewer";
        assertSame(viewer, p.name(viewer, viewer, online::get), "the viewer keeps its own name");
        String fakeLine = "§aKills: 3";
        assertSame(fakeLine, p.name(fakeLine, viewer, online::get));
        assertEquals(p.of(ALICE, n -> false), p.name("Alice", viewer, online::get));
        String lowerCase = "alice";
        assertSame(lowerCase, p.name(lowerCase, viewer, online::get), "names are exact-case");
    }

    @Test
    void teamListIsRewrittenInOrderOrLeftAlone() {
        Pseudonyms p = viewer();
        assertNull(p.names(Arrays.asList("Viewer", "npc"), "Viewer", online::get));
        assertNull(p.names(Collections.<String>emptyList(), "Viewer", online::get));
        List<String> team = p.names(Arrays.asList("Viewer", "Alice", "npc", "Bob"), "Viewer", online::get);
        assertEquals(Arrays.asList("Viewer", p.get(ALICE), "npc", p.get(BOB)), team);
    }
}
