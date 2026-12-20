package com.rajozost.anticheat.core.shield;

import com.rajozost.anticheat.core.util.IntObjectMap;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Anti-Nametags for one viewer. Every other player's profile reaches the client under one shared name
 * ({@link ShieldSettings#fakeName()}), so a Nametags or Teams module that reads the entity's name sees the same name
 * on everyone. The real name is shown by an invisible marker armor stand riding the player (a ridden entity's own
 * nametag is not drawn by vanilla), labelled like vanilla would label the player: team prefix, name, suffix, hidden by
 * the team's nametag visibility, invisibility and shown dimmed while sneaking. The tab list gets the same label as the
 * entry's display name.
 *
 * <p>This class keeps what the label depends on: the scoreboard teams the client was sent (read, never rewritten),
 * the real names behind the tab entries, and one {@link Tag} per spawned player. Owned by the viewer's network thread.
 */
public final class NameTags {

    /** Metadata index 0 bits (1.8): sneaking and invisible. */
    public static final int FLAG_SNEAKING = 0x02;
    public static final int FLAG_INVISIBLE = 0x20;
    /** Armor stand flags (metadata index 10): small (label half as high), no base plate, marker (no hitbox). */
    public static final int STAND_FLAGS = 0x01 | 0x08 | 0x10;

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
    }

    private static final class Team {
        String prefix = "";
        String suffix = "";
        Visibility visibility = Visibility.ALWAYS;
        boolean seeFriendlyInvisibles;
        final Set<String> members = new HashSet<>();
    }

    private final Map<String, Team> teams = new HashMap<>();
    private final Map<String, Team> teamOf = new HashMap<>();
    private final Map<UUID, String> realNames = new HashMap<>();
    private final Map<UUID, String> tabLabels = new HashMap<>();
    private final Set<UUID> serverDisplayNames = new HashSet<>();
    private final IntObjectMap<Tag> tags = new IntObjectMap<>(64);

    /** The stand's entity id for a player entity: negative, never used by the server, a pure function of the id. */
    public static int standId(int playerEntityId) {
        return Integer.MIN_VALUE + (playerEntityId & 0x7FFFFFFF);
    }

    // ---- scoreboard teams (S3E, read only) ----------------------------------------------------------------------

    /** Mode 0. Vanilla throws on an existing name; here the team is replaced. */
    public void createTeam(String name, String prefix, String suffix, Visibility visibility,
                           boolean seeFriendlyInvisibles, Collection<String> members) {
        removeTeam(name);
        Team t = new Team();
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

    /** A tab entry added under the fake name; {@code serverDisplayName}: the server set its own display name. */
    public void tabAdded(UUID uuid, String realName, boolean serverDisplayName) {
        realNames.put(uuid, realName);
        tabLabels.remove(uuid);
        if (serverDisplayName) {
            serverDisplayNames.add(uuid);
        } else {
            serverDisplayNames.remove(uuid);
        }
    }

    public void tabRemoved(UUID uuid) {
        realNames.remove(uuid);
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

    // ---- stands ----------------------------------------------------------------------------------------------------

    /** A renamed player was spawned (metadata flags from the spawn packet). */
    public Tag spawned(int entityId, String realName, int flags) {
        Tag t = new Tag(entityId, realName, flags);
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
