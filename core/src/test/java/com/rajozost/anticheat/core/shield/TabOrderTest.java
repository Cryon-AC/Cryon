package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tab list of a client that knows the others by made-up names is in the order the real names give. */
class TabOrderTest {

    private static final String VIEWER = "Mason";

    /** A client's scoreboard, which throws where the real one does. */
    private static final class Client implements NameTags.TeamSink {
        final Map<String, String> teamOf = new HashMap<>();
        final Set<String> teams = new HashSet<>();

        @Override
        public void join(String team, List<String> members, boolean create) {
            assertEquals(create, teams.add(team), "team " + team);
            assertTrue(team.length() <= 16, team);
            assertFalse(members.isEmpty());
            members.forEach(m -> teamOf.put(m, team));
        }

        @Override
        public void remove(String team) {
            assertTrue(teams.remove(team), team);
            teamOf.values().removeIf(team::equals);
        }
    }

    private static List<String> order(Map<String, String> teamOfName) {
        return teamOfName.entrySet().stream().sorted(Comparator.<Map.Entry<String, String>, String>comparing(
                Map.Entry::getValue).thenComparing(Map.Entry::getKey)).map(Map.Entry::getKey).collect(Collectors.toList());
    }

    @Test
    void theOrderIsThatOfTheRealNames() {
        String[] ranks = {"", "0", "1admin", "1admin2", "2vip", "2viq", "z", "fifteen_letters", "a", "A"};
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            NameTags tags = new NameTags();
            Client client = new Client();
            Map<String, String> real = new HashMap<>();
            Map<String, UUID> ids = new HashMap<>();
            real.put(VIEWER, "");
            for (String rank : ranks) {
                if (!rank.isEmpty()) {
                    tags.createTeam(rank, "", "", NameTags.Visibility.ALWAYS, false, Collections.emptyList());
                }
            }
            for (int step = 0; step < 60; step++) {
                List<String> names = new ArrayList<>(real.keySet());
                String some = names.get(r.nextInt(names.size()));
                int kind = r.nextInt(5);
                if (kind < 2) {
                    String name = name(r);
                    if (real.putIfAbsent(name, "") == null) {
                        ids.put(name, new UUID(seed, step));
                        String alias = tags.tabAdded(ids.get(name), name, "ANTICHEAT", false);
                        assertTrue(alias.matches("#[0-9A-Z]{6}ANTICHEAT"), alias);
                    }
                } else if (kind == 2 && !some.equals(VIEWER)) {
                    String rank = real.remove(some);
                    if (!rank.isEmpty()) {
                        tags.removeMembers(rank, Collections.singletonList(some));
                    }
                    tags.tabRemoved(ids.remove(some));
                } else {
                    String rank = ranks[r.nextInt(ranks.length)];
                    if (!rank.isEmpty()) {
                        tags.addMembers(rank, Collections.singletonList(some));
                    } else if (!real.get(some).isEmpty()) {
                        tags.removeMembers(real.get(some), Collections.singletonList(some));
                    }
                    real.put(some, rank);
                }
                tags.sort(VIEWER, client);
                Map<String, String> shown = new HashMap<>();
                for (String name : real.keySet()) {
                    String alias = name.equals(VIEWER) ? VIEWER : tags.alias(name);
                    shown.put(alias, name.equals(VIEWER) ? real.get(name) : client.teamOf.get(alias));
                    if (!name.equals(VIEWER)) {
                        assertNotEquals(real.get(VIEWER).isEmpty() ? null : real.get(VIEWER), client.teamOf.get(alias),
                                "a teammate for a Teams module");
                    }
                }
                List<String> expected = order(real).stream().map(n -> n.equals(VIEWER) ? n : tags.alias(n))
                        .collect(Collectors.toList());
                assertEquals(expected, order(shown), "seed " + seed + ", step " + step);
            }
        }
    }

    private static String name(Random r) {
        StringBuilder b = new StringBuilder();
        for (int n = 3 + r.nextInt(4); n > 0; n--) {
            b.append("AaMmZz09_".charAt(r.nextInt(9)));
        }
        return b.toString();
    }

    /** No name fits between two of 16 letters that end differently: the others are still in order among themselves. */
    @Test
    void teamsOfFullLength() {
        NameTags tags = new NameTags();
        Client client = new Client();
        List<String> names = Arrays.asList("Zoe", "Yan", "Xia");
        for (int i = 0; i < 3; i++) {
            tags.createTeam("sixteen_letters" + i, "", "", NameTags.Visibility.ALWAYS, false,
                    Collections.singletonList(names.get(i)));
            tags.tabAdded(new UUID(0, i), names.get(i), "ANTICHEAT", false);
        }
        tags.sort(VIEWER, client);
        assertEquals(names.stream().map(tags::alias).collect(Collectors.toList()), order(client.teamOf));
    }

    /** Players who come in the order of their names use up the room between two; every name stays its own. */
    @Test
    void namesAreNeverShared() {
        AliasCodes codes = new AliasCodes(1L);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2_000; i++) {
            assertTrue(seen.add(codes.take(String.format("Player%05d", i), "ANTICHEAT")));
        }
        assertEquals("#", codes.take("Long", "a_name_of_sixteen").substring(0, 1));
        assertEquals(16, codes.take("Long2", "a_name_of_sixtee").length());
    }
}
