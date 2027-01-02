package com.rajozost.anticheat.core.shield;

import com.rajozost.anticheat.core.util.IntObjectMap;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Anti-Nametags for one viewer. Every other player's profile reaches the client under a made-up name ({@link AliasCodes}),
 * and that is what a Nametags or Teams module that reads the entity's name sees; the name is in a team whose nametag
 * visibility is {@code never}, so vanilla does not draw it ({@link SortTeams}). The real
 * name is shown by an invisible marker armor stand that follows the player packet for packet, placed so its label is
 * where vanilla draws a player's ({@link #LABEL_OFFSET}), labelled like vanilla would label the player: team prefix,
 * name, suffix, hidden by the team's nametag visibility and invisibility, dimmed and lowered while sneaking. The tab
 * list gets the same label as the entry's display name, in the same order as with the real names. What the server shows
 * below the names ({@link DrawnScores#line}) is on a second stand, where and when vanilla draws it ({@link Tag#line}).
 *
 * <p>This class keeps what the label depends on: the scoreboard teams the client was sent (read, never rewritten),
 * the real names behind the tab entries, and one {@link Tag} per spawned player. Owned by the viewer's network thread.
 */
public final class NameTags {

    /** Metadata index 0 bits (1.8): sneaking and invisible. */
    public static final int FLAG_SNEAKING = 0x02;
    public static final int FLAG_INVISIBLE = 0x20;
    /**
     * Armor stand flags (metadata index 10): no gravity (the client never moves it by itself), no base plate, marker
     * (no hitbox; the 1.8.9 client sizes a marker 0 x 0, so its label is drawn 0.5 above its feet).
     */
    public static final int STAND_FLAGS = 0x02 | 0x08 | 0x10;
    /**
     * Stand height above the player's feet, in 1/32: vanilla draws a player's label at height 1.8 + 0.5, a marker's
     * at 0.5, so 1.8 (57.6, rounded up: 0.4 mm higher than vanilla).
     */
    public static final int LABEL_OFFSET = 58;
    /** A sneaking player is rendered 0.125 lower (1/32), label included ({@code RenderPlayer.doRender}). */
    public static final int SNEAK_DROP = 4;
    /** The name is this much higher over a line: 9 x 1.15 x 0.02666667 blocks ({@code RenderPlayer.renderOffsetLivingLabel}). */
    public static final int LINE_HEIGHT = 9;
    /** Vanilla draws the line to players nearer than 10 blocks; it goes again a little further off, not at every step. */
    private static final double LINE_NEAR = 10.0D * 32.0D;
    private static final double LINE_FAR = 10.5D * 32.0D;

    /** Vanilla nametag visibility of a team (1.8 ids). */
    public enum Visibility {
        ALWAYS, NEVER, HIDE_FOR_OTHER_TEAMS, HIDE_FOR_OWN_TEAM;

        public static Visibility of(String id) {
            if ("never".equals(id)) {
                return NEVER;
            }
            if ("hideForOtherTeams".equals(id)) {
                return HIDE_FOR_OTHER_TEAMS;
            }
            if ("hideForOwnTeam".equals(id)) {
                return HIDE_FOR_OWN_TEAM;
            }
            return ALWAYS;
        }
    }

    /** One player entity of another connected player, and the label last sent for its stand. */
    public static final class Tag {
        public final int entityId;
        public final int standId;
        public final String realName;
        /** The player's position as the client's {@code serverPos} has it (1/32), from spawn, moves and teleports. */
        public int x;
        public int y;
        public int z;
        /** The player rides a vehicle: the stand rides the player meanwhile (the server stops moving the player). */
        public boolean riding;
        /** Platform state of the stand (its reusable move packet). */
        public Object handle;
        /** The line below the name that its stand shows now; null: there is no such stand. */
        public String line;
        /** As {@link #handle}, for the line. */
        public Object lineHandle;
        int flags;
        String sentLabel;
        boolean sentShown;
        int sentFlags;

        Tag(int entityId, String realName, int flags) {
            this.entityId = entityId;
            this.standId = standId(entityId);
            this.realName = realName;
            this.flags = flags;
        }

        public String sentLabel() {
            return sentLabel;
        }

        public boolean sentShown() {
            return sentShown;
        }

        public int sentFlags() {
            return sentFlags;
        }

        /** The stand's height above the player's position (1/32) for the flags and the line last sent. */
        public int standOffset() {
            return LABEL_OFFSET - ((sentFlags & FLAG_SNEAKING) != 0 ? SNEAK_DROP : 0) + (line != null ? LINE_HEIGHT : 0);
        }

        /** The entity id of the line's stand: negative as the other, and never the same. */
        public int lineId() {
            return standId + (1 << 30);
        }

        /**
         * Whether vanilla draws the line below the name to a viewer there (1/32): near by, with the name, not while
         * sneaking. Not on a vehicle: a player carries one stand.
         */
        public boolean drawsLine(double viewerX, double viewerY, double viewerZ) {
            double dx = viewerX - x;
            double dy = viewerY - y;
            double dz = viewerZ - z;
            double reach = line != null ? LINE_FAR : LINE_NEAR;
            return sentShown && !riding && (sentFlags & FLAG_SNEAKING) == 0 && dx * dx + dy * dy + dz * dz < reach * reach;
        }
    }

    private static final class Team {
        final String name;
        String prefix = "";
        String suffix = "";
        Visibility visibility = Visibility.ALWAYS;
        boolean seeFriendlyInvisibles;
        final Set<String> members = new HashSet<>();

        Team(String name) {
            this.name = name;
        }
    }

    private final Map<String, Team> teams = new HashMap<>();
    private final Map<String, Team> teamOf = new HashMap<>();
    private final Map<UUID, String> realNames = new HashMap<>();
    private final Map<UUID, String> tabLabels = new HashMap<>();
    private final Set<UUID> serverDisplayNames = new HashSet<>();
    private final IntObjectMap<Tag> tags = new IntObjectMap<>(64);
    private final AliasCodes codes = new AliasCodes(System.nanoTime());
    private final Map<String, String> aliases = new HashMap<>();
    private final SortTeams sorted = new SortTeams();

    /** The stand's entity id for a player entity: negative, never used by the server, a pure function of the id. */
    public static int standId(int playerEntityId) {
        return Integer.MIN_VALUE + (playerEntityId & 0x7FFFFFFF);
    }

    // ---- scoreboard teams (S3E, read only) ----------------------------------------------------------------------

    /** Mode 0. Vanilla throws on an existing name; here the team is replaced. */
    public void createTeam(String name, String prefix, String suffix, Visibility visibility,
                           boolean seeFriendlyInvisibles, Collection<String> members) {
        removeTeam(name);
        Team t = new Team(name);
        teams.put(name, t);
        updateTeam(name, prefix, suffix, visibility, seeFriendlyInvisibles);
        addMembers(name, members);
    }

    /** Mode 1. */
    public void removeTeam(String name) {
        Team t = teams.remove(name);
        if (t != null) {
            for (String m : t.members) {
                teamOf.remove(m);
            }
        }
    }

    /** Mode 2. */
    public void updateTeam(String name, String prefix, String suffix, Visibility visibility,
                           boolean seeFriendlyInvisibles) {
        Team t = teams.get(name);
        if (t == null) {
            return;
        }
        t.prefix = prefix == null ? "" : prefix;
        t.suffix = suffix == null ? "" : suffix;
        t.visibility = visibility == null ? Visibility.ALWAYS : visibility;
        t.seeFriendlyInvisibles = seeFriendlyInvisibles;
    }

    /** Mode 3: like vanilla, a member leaves its previous team. */
    public void addMembers(String name, Collection<String> members) {
        Team t = teams.get(name);
        if (t == null || members == null) {
            return;
        }
        for (String m : members) {
            Team before = teamOf.put(m, t);
            if (before != null && before != t) {
                before.members.remove(m);
            }
            t.members.add(m);
        }
    }

    /** Mode 4: only members of that team leave. */
    public void removeMembers(String name, Collection<String> members) {
        Team t = teams.get(name);
        if (t == null || members == null) {
            return;
        }
        for (String m : members) {
            if (t.members.remove(m)) {
                teamOf.remove(m);
            }
        }
    }

    /** Join game: the client starts with an empty scoreboard and no entities. */
    public void clear() {
        sorted.clear();
        teams.clear();
        teamOf.clear();
        tags.clear();
    }

    // ---- what vanilla would show ----------------------------------------------------------------------------------

    /** Team prefix, name and suffix: the label vanilla draws over the player and in the tab list. */
    public String label(String realName) {
        Team t = teamOf.get(realName);
        return t == null || (t.prefix.isEmpty() && t.suffix.isEmpty()) ? realName : t.prefix + realName + t.suffix;
    }

    /**
     * Whether vanilla draws the nametag of {@code realName} with these metadata flags for {@code viewerName}
     * ({@code RendererLivingEntity.canRenderName}): team visibility, and invisibility unless a teammate may see
     * friendly invisibles.
     */
    public boolean shown(String realName, int flags, String viewerName) {
        Team target = teamOf.get(realName);
        Team own = viewerName == null ? null : teamOf.get(viewerName);
        if (target != null) {
            switch (target.visibility) {
                case NEVER:
                    return false;
                case HIDE_FOR_OTHER_TEAMS:
                    if (own != null && own != target) {
                        return false;
                    }
                    break;
                case HIDE_FOR_OWN_TEAM:
                    if (own != null && own == target) {
                        return false;
                    }
                    break;
                default:
                    break;
            }
        }
        if ((flags & FLAG_INVISIBLE) != 0) {
            return target != null && own == target && target.seeFriendlyInvisibles;
        }
        return true;
    }

    // ---- tab list --------------------------------------------------------------------------------------------------

    /**
     * A tab entry added: the made-up name it goes out with, which ends in {@code fakeName}. {@code serverDisplayName}: the
     * server set its own display name.
     */
    public String tabAdded(UUID uuid, String realName, String fakeName, boolean serverDisplayName) {
        String before = realNames.put(uuid, realName);
        if (before != null && !before.equals(realName)) {
            forget(before);
        }
        tabLabels.remove(uuid);
        if (serverDisplayName) {
            serverDisplayNames.add(uuid);
        } else {
            serverDisplayNames.remove(uuid);
        }
        return aliases.computeIfAbsent(realName, n -> codes.take(n, fakeName));
    }

    private void forget(String realName) {
        codes.free(realName);
        String alias = aliases.remove(realName);
        if (alias != null) {
            sorted.gone(alias);
        }
    }

    public void tabRemoved(UUID uuid) {
        String real = realNames.remove(uuid);
        if (real != null) {
            forget(real);
        }
        tabLabels.remove(uuid);
        serverDisplayNames.remove(uuid);
    }

    /** The server changed a renamed entry's display name ({@code set}: to its own, else cleared). */
    public void serverDisplayName(UUID uuid, boolean set) {
        if (set) {
            serverDisplayNames.add(uuid);
        } else {
            serverDisplayNames.remove(uuid);
        }
        tabLabels.remove(uuid);
    }

    /** The name this client knows {@code realName} by; null: no renamed player in its tab list. */
    public String alias(String realName) {
        return aliases.get(realName);
    }

    /** Sends the teams that put the made-up names where the real ones would be, as far as they have changed. */
    public void sort(String viewerName, TeamSink out) {
        String own = team(viewerName);
        for (Map.Entry<String, String> e : aliases.entrySet()) {
            sorted.place(e.getValue(), SortTeams.beside(team(e.getKey()), e.getKey(), own, viewerName));
        }
        sorted.flush(out);
    }

    private String team(String realName) {
        Team t = teamOf.get(realName);
        return t == null ? "" : t.name;
    }

    /** The real name behind a renamed tab entry, or null. */
    public String realName(UUID uuid) {
        return realNames.get(uuid);
    }

    /**
     * The tab display name to send now for a renamed entry: its label, or null when the server set its own or the
     * label was already sent. Remembered as sent.
     */
    public String tabLabelToSend(UUID uuid) {
        String real = realNames.get(uuid);
        if (real == null || serverDisplayNames.contains(uuid)) {
            return null;
        }
        String label = label(real);
        if (label.equals(tabLabels.get(uuid))) {
            return null;
        }
        tabLabels.put(uuid, label);
        return label;
    }

    /** Renamed tab entries, for a refresh after a team change. */
    public Collection<UUID> tabEntries() {
        return realNames.keySet();
    }

    /** Takes the teams of {@link #sort}, in order. */
    public interface TeamSink {
        /** {@code members} go to {@code team}, leaving the one they were in; {@code create}: it is new to the client. */
        void join(String team, List<String> members, boolean create);

        void remove(String team);
    }

    // ---- stands ----------------------------------------------------------------------------------------------------

    /** A renamed player was spawned at {@code x, y, z} (1/32) with the spawn packet's metadata flags. */
    public Tag spawned(int entityId, String realName, int flags, int x, int y, int z) {
        Tag t = new Tag(entityId, realName, flags);
        t.x = x;
        t.y = y;
        t.z = z;
        tags.put(entityId, t);
        return t;
    }

    public Tag tag(int entityId) {
        return tags.get(entityId);
    }

    /** The player entity is gone; its stand goes with it. */
    public Tag destroyed(int entityId) {
        return tags.remove(entityId);
    }

    /** Respawn: the client forgets every entity (the scoreboard stays). */
    public void entitiesCleared() {
        tags.clear();
    }

    /** Metadata index 0 of a tagged player. */
    public void flags(Tag tag, int flags) {
        tag.flags = flags;
    }

    /**
     * True when the stand's label, visibility or flags differ from what was last sent; they are then remembered as
     * sent ({@link Tag#sentLabel()}, {@link Tag#sentShown()}, {@link Tag#sentFlags()}).
     */
    public boolean refresh(Tag tag, String viewerName) {
        String label = label(tag.realName);
        boolean shown = shown(tag.realName, tag.flags, viewerName);
        int flags = FLAG_INVISIBLE | (tag.flags & FLAG_SNEAKING);
        if (label.equals(tag.sentLabel) && shown == tag.sentShown && flags == tag.sentFlags) {
            return false;
        }
        tag.sentLabel = label;
        tag.sentShown = shown;
        tag.sentFlags = flags;
        return true;
    }

    /** Spawned stands, for a refresh after a team change: slots of {@link #tagSlot}. */
    public int tagCapacity() {
        return tags.capacity();
    }

    public Tag tagSlot(int slot) {
        return tags.valueAt(slot);
    }
}
