package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PseudonymsTest {

    private static final UUID ALICE = new UUID(1, 1);
    private static final UUID BOB = new UUID(2, 2);

    private final Map<String, UUID> online = new HashMap<>();

    PseudonymsTest() {
        online.put("Alice", ALICE);
        online.put("Bob", BOB);
        online.put("Viewer", new UUID(3, 3));
    }

    @Test
    void stableValidAndUniquePerViewer() {
        Pseudonyms p = new Pseudonyms(new Random(1));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String name = p.of(new UUID(10, i), n -> false);
            assertTrue(name.length() <= 16, name);
            assertTrue(name.matches("[A-Za-z0-9_]{3,16}"), name);
            assertTrue(seen.add(name), "duplicate " + name);
        }
        String alice = p.of(ALICE, n -> false);
        assertEquals(alice, p.of(ALICE, n -> false));
        assertEquals(alice, p.get(ALICE));
        assertNull(p.get(BOB));
    }

    @Test
    void neverAssignsANameThatIsTakenOrAlreadyUsed() {
        // Candidates in order: aaaaaa, aaaaaa again, bbbbbb, cccccc.
        int[] rounds = {0, 0, 1, 2};
        Random repeating = new Random() {
            private static final long serialVersionUID = 1L;
            private int calls;

            @Override
            public int nextInt(int bound) {
                return rounds[Math.min(calls++ / 6, rounds.length - 1)];
            }
        };
        Pseudonyms p = new Pseudonyms(repeating);
        String first = p.of(ALICE, n -> false);
        assertEquals("Playeraaaaaa", first);
        String second = p.of(BOB, n -> n.equals("Playerbbbbbb"));
        assertEquals("Playercccccc", second, "aaaaaa is used by this viewer, bbbbbb is taken");
    }

    @Test
    void differentViewersSeeDifferentPseudonyms() {
        String a = new Pseudonyms(new Random(1)).of(ALICE, n -> false);
        String b = new Pseudonyms(new Random(2)).of(ALICE, n -> false);
        assertNotEquals(a, b);
    }

    @Test
    void scoreboardNamesMapOnlyOtherOnlinePlayers() {
        Pseudonyms p = new Pseudonyms(new Random(7));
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
        Pseudonyms p = new Pseudonyms(new Random(7));
        assertNull(p.names(Arrays.asList("Viewer", "npc"), "Viewer", online::get));
        assertNull(p.names(Collections.<String>emptyList(), "Viewer", online::get));
        List<String> team = p.names(Arrays.asList("Viewer", "Alice", "npc", "Bob"), "Viewer", online::get);
        assertEquals(Arrays.asList("Viewer", p.get(ALICE), "npc", p.get(BOB)), team);
    }

    @Test
    void pseudonymAvoidsOnlineNames() {
        Map<String, UUID> crowded = new HashMap<>(online);
        Random fixed = new Random() {
            private static final long serialVersionUID = 1L;
            private int calls;

            @Override
            public int nextInt(int bound) {
                return calls++ < 6 ? 0 : 2;
            }
        };
        crowded.put("Playeraaaaaa", new UUID(9, 9)); // a real player happens to have the first candidate
        String spoofed = new Pseudonyms(fixed).name("Alice", "Viewer", crowded::get);
        assertEquals("Playercccccc", spoofed);
    }
}
