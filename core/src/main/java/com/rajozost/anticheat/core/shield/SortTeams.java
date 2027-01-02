package com.rajozost.anticheat.core.shield;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Teams only one client has, for the made-up names of the others ({@link AliasCodes}): each sorts in the tab list right
 * beside the team its players are really in, hides the name tag and has no colour. The client compares the team's name
 * (empty without a team), then the profile's ({@code GuiPlayerTabOverlay.PlayerComparator}). The viewer stays in its own
 * team: who shares it is in one just before or just after, by name, so a Teams module finds no teammate. Owned by the
 * viewer's network thread.
 */
final class SortTeams {

    private static final int MAX_NAME = 16;
    /** Sorts before whatever a server writes in a name. */
    private static final char FIRST = '\u0001';
    /** From the private use area: after whatever a server writes, and never the name of a team of its own. */
    private static final char LAST = '\uE000';

    private final Map<String, String> teamOf = new HashMap<>();
    private final Map<String, int[]> sizes = new HashMap<>();
    private final Map<String, List<String>> joins = new LinkedHashMap<>();
    private final Set<String> left = new LinkedHashSet<>();

    /** The team for a player in {@code team}, seen by a viewer in {@code viewerTeam}; "" is none. */
    static String beside(String team, String name, String viewerTeam, String viewerName) {
        return team.equals(viewerTeam) && viewerName != null && name.compareTo(viewerName) < 0 ? before(team) : after(team);
    }

    private static String after(String team) {
        return team.length() < MAX_NAME ? team + FIRST : squeezed(team, 0);
    }

    private static String before(String team) {
        if (team.isEmpty()) {
            return team; // the same as no team; the mark of the made-up names sorts them before the viewer's
        }
        int last = team.length() - 1;
        return team.length() < MAX_NAME
                ? team.substring(0, last) + (char) Math.max(0, team.charAt(last) - 1) + LAST : squeezed(team, 1);
    }

    /**
     * No name fits between two of full length that differ in the last character only: these sort after all teams that
     * begin alike, in the right order among themselves.
     */
    private static String squeezed(String team, int before) {
        int last = (team.charAt(MAX_NAME - 1) * 2 + 1 - before) % 0x1800;
        return team.substring(0, MAX_NAME - 1) + (char) (LAST + last);
    }

    /** Puts a made-up name into a team; what changes goes out with {@link #flush}. */
    void place(String alias, String team) {
        String now = teamOf.put(alias, team);
        if (team.equals(now)) {
            return;
        }
        if (now != null) {
            leave(now, alias);
        }
        sizes.computeIfAbsent(team, t -> new int[2])[0]++;
        joins.computeIfAbsent(team, t -> new ArrayList<>()).add(alias);
    }

    /** The player has left the tab list. */
    void gone(String alias) {
        String now = teamOf.remove(alias);
        if (now != null) {
            leave(now, alias);
        }
    }

    private void leave(String team, String alias) {
        sizes.get(team)[0]--;
        left.add(team);
        List<String> waiting = joins.get(team);
        if (waiting != null) {
            waiting.remove(alias);
        }
    }

    void flush(NameTags.TeamSink out) {
        for (Map.Entry<String, List<String>> e : joins.entrySet()) {
            int[] size = sizes.get(e.getKey());
            if (!e.getValue().isEmpty()) {
                out.join(e.getKey(), Collections.unmodifiableList(e.getValue()), size[1] == 0);
                size[1] = 1;
            }
        }
        joins.clear();
        for (String team : left) {
            int[] size = sizes.get(team);
            if (size != null && size[0] == 0) {
                sizes.remove(team);
                if (size[1] != 0) {
                    out.remove(team);
                }
            }
        }
        left.clear();
    }

    /** Join game: the client starts with an empty scoreboard. */
    void clear() {
        teamOf.clear();
        sizes.clear();
        joins.clear();
        left.clear();
    }
}
