package com.rajozost.anticheat.core.shield;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * The scores the client would draw of the others if it knew their names: an objective in the tab list and one below the
 * name, as the server sends them. A client behind {@link NameTags} gets those of the tab list under the made-up names, and
 * the line below the name on a stand. What goes out under the real names is {@link HiddenScores}' to say. Owned by the
 * viewer's network thread.
 */
public final class DrawnScores {

    public static final int LIST = 0;
    public static final int BELOW_NAME = 2;
    /** Display slots of 1.8 ({@link HiddenScores}). */
    private static final int SLOTS = 19;
    /** Scores kept of players who are not on, per objective: a server may send those of everyone it has ever seen. */
    private static final int MOST_ABSENT = 512;

    private static final class Objective {
        final String name;
        String title;
        /** Shown in a sidebar and nowhere else: the client draws it itself. */
        boolean sidebarOnly;
        final Map<String, Integer> scores = new HashMap<>();

        Objective(String name, String title) {
            this.name = name;
            this.title = title;
        }
    }

    private final Map<String, Objective> objectives = new HashMap<>();
    private final Objective[] shown = new Objective[SLOTS];

    // ---- objectives (S3B, S3D) ------------------------------------------------------------------------------------

    public void created(String name, String title) {
        removed(name);
        objectives.put(name, new Objective(name, title));
    }

    public void updated(String name, String title) {
        Objective o = objectives.get(name);
        if (o != null) {
            o.title = title;
        }
    }

    public void removed(String name) {
        Objective o = objectives.remove(name);
        for (int i = 0; o != null && i < SLOTS; i++) {
            shown[i] = shown[i] == o ? null : shown[i];
        }
    }

    public void displayed(int slot, String name) {
        if (slot < 0 || slot >= SLOTS) {
            return;
        }
        Objective before = shown[slot];
        Objective next = objectives.get(name);
        shown[slot] = next;
        moved(before);
        moved(next);
    }

    private void moved(Objective o) {
        if (o == null) {
            return;
        }
        boolean sidebar = false;
        for (int i = 0; i < SLOTS; i++) {
            sidebar |= shown[i] == o;
        }
        o.sidebarOnly = sidebar && o != shown[LIST] && o != shown[BELOW_NAME];
        if (o.sidebarOnly) {
            o.scores.clear();
        }
    }

    /** Whether the scores of an objective are to be read though it is in a sidebar. */
    public boolean any() {
        return shown[LIST] != null || shown[BELOW_NAME] != null;
    }

    /** The objective in the tab list, or null. */
    public String list() {
        return shown[LIST] == null ? null : shown[LIST].name;
    }

    /** The objective below the names, or null. */
    public String belowName() {
        return shown[BELOW_NAME] == null ? null : shown[BELOW_NAME].name;
    }

    // ---- scores (S3C) ---------------------------------------------------------------------------------------------

    /** {@code online}: the owner is a player on this server. */
    public void score(String objective, String owner, int value, boolean online) {
        Objective o = objectives.get(objective);
        if (o != null && !o.sidebarOnly
                && (online || o.scores.size() < MOST_ABSENT || o.scores.containsKey(owner))) {
            o.scores.put(owner, value);
        }
    }

    /** A player has left; the server sends the same score no second time when it comes back. */
    public void left(String owner) {
        for (Objective o : objectives.values()) {
            if (o.scores.size() > MOST_ABSENT) {
                o.scores.remove(owner);
            }
        }
    }

    /** Of one objective, or of all with an empty name. */
    public void scoreRemoved(String objective, String owner) {
        if (objective == null || objective.isEmpty()) {
            for (Objective o : objectives.values()) {
                o.scores.remove(owner);
            }
            return;
        }
        Objective o = objectives.get(objective);
        if (o != null) {
            o.scores.remove(owner);
        }
    }

    /** What the tab list shows for {@code owner}, or null if the server has sent no score of its. */
    public Integer inList(String owner) {
        Objective o = shown[LIST];
        return o == null ? null : o.scores.get(owner);
    }

    /** The line below {@code owner}'s name ({@code RenderPlayer.renderOffsetLivingLabel}); null: there is none. */
    public String line(String owner) {
        Objective o = shown[BELOW_NAME];
        if (o == null) {
            return null;
        }
        Integer score = o.scores.get(owner);
        return (score == null ? 0 : score) + " " + o.title;
    }

    /** Join game: the client starts with an empty scoreboard. */
    public void clear() {
        objectives.clear();
        Arrays.fill(shown, null);
    }
}
