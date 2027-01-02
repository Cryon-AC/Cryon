package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.rajozost.anticheat.core.shield.NameTags;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The names part of {@link EspShield}: the tab list and the scoreboard teams of a client that gets made-up names
 * ({@link NameTags}). The stands over the heads: {@link NameStands}. Viewer's network thread.
 */
final class NameShield {

    private final SessionRegistry sessions;
    private final TabNames texts;
    private final ScoreShield scores;
    /** Every team that only a client has: no colour, name tags hidden. */
    private final WrapperPlayServerTeams.ScoreBoardTeamInfo hidden = emptyTeam();

    NameShield(SessionRegistry sessions, TabNames texts, ScoreShield scores, Logger logger) {
        this.sessions = sessions;
        this.texts = texts;
        this.scores = scores;
        if (hidden == null) {
            logger.warning("Anti-ESP: cannot build a team with this PacketEvents; made-up names show over players");
        }
    }

    /** After the current packet: the teams that hide the made-up names and put them in the order of the real ones. */
    void sort(PacketSendEvent event, User user, NameTags tags) {
        if (hidden == null) {
            return;
        }
        tags.sort(user.getName(), new NameTags.TeamSink() {
            @Override
            public void join(String team, List<String> members, boolean create) {
                List<String> names = new ArrayList<>(members);
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerTeams(team,
                        create ? WrapperPlayServerTeams.TeamMode.CREATE : WrapperPlayServerTeams.TeamMode.ADD_ENTITIES,
                        create ? hidden : null, names)));
            }

            @Override
            public void remove(String team) {
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerTeams(team,
                        WrapperPlayServerTeams.TeamMode.REMOVE, (WrapperPlayServerTeams.ScoreBoardTeamInfo) null,
                        Collections.<String>emptyList())));
            }
        });
    }

    void playerInfo(PacketSendEvent event, Session session, ShieldView view, String fakeName) {
        WrapperPlayServerPlayerInfo info = new WrapperPlayServerPlayerInfo(event);
        WrapperPlayServerPlayerInfo.Action action = info.getAction();
        NameTags tags = view.tags;
        if (action == WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER) {
            for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
                if (entry.getUserProfile() != null) {
                    String real = tags.realName(entry.getUserProfile().getUUID());
                    if (real != null) {
                        scores.left(event, session.user(), view, real);
                    }
                    tags.tabRemoved(entry.getUserProfile().getUUID());
                }
            }
            return;
        }
        boolean add = action == WrapperPlayServerPlayerInfo.Action.ADD_PLAYER;
        if (!add && action != WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME) {
            return;
        }
        UUID viewer = session.user().getUUID();
        boolean changed = false;
        for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
            UserProfile profile = entry.getUserProfile();
            UUID target = profile == null ? null : profile.getUUID();
            boolean serverDisplay = texts.has(entry);
            if (add) {
                // Only real connected players other than the viewer: NPCs and fake tab entries keep their names.
                if (target == null || target.equals(viewer) || sessions.get(target) == null
                        || profile.getName() == null) {
                    continue;
                }
                String alias = tags.tabAdded(target, profile.getName(), fakeName, serverDisplay);
                // Same UUID and skin textures, a made-up name. The decoded entry belongs to this viewer.
                entry.setUserProfile(new UserProfile(target, alias, profile.getTextureProperties()));
                scores.joined(event, session.user(), view, profile.getName(), alias);
                changed = true;
            } else {
                if (target == null || tags.realName(target) == null) {
                    continue;
                }
                tags.serverDisplayName(target, serverDisplay);
            }
            String label = tags.tabLabelToSend(target);
            if (label != null) {
                texts.set(entry, label);
                changed = true;
            }
        }
        if (changed) {
            event.markForReEncode(true);
            if (add) {
                sort(event, session.user(), tags);
            }
        }
    }

    /** A team without name, prefix or suffix, its nametags hidden; null if this PacketEvents cannot build one. */
    private static WrapperPlayServerTeams.ScoreBoardTeamInfo emptyTeam() {
        try {
            for (Constructor<?> k : WrapperPlayServerTeams.ScoreBoardTeamInfo.class.getConstructors()) {
                if (k.getParameterTypes().length == 7 && k.getParameterTypes()[0] == LegacyComponent.class) {
                    // LegacyComponent's other constructor names Adventure's Component, which is not on the compile path.
                    LegacyComponent none = LegacyComponent.class.getConstructor(String.class).newInstance("");
                    return (WrapperPlayServerTeams.ScoreBoardTeamInfo) k.newInstance(none, none, none,
                            WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.ALWAYS,
                            null, WrapperPlayServerTeams.OptionData.NONE);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Teams are read, never rewritten: the server's teams keep naming real players (the made-up names are in none of
     * them, so a Teams module finds no teammate). A change can move a label or hide a name, so stands and tab entries
     * are refreshed after the packet.
     */
    void teams(PacketSendEvent event, Session session, NameTags tags) {
        if (readTeam(event, tags)) {
            refreshAll(event, session.user(), tags);
            if (((WrapperPlayServerTeams) event.getLastUsedWrapper()).getTeamMode() != WrapperPlayServerTeams.TeamMode.UPDATE) {
                sort(event, session.user(), tags); // a new colour or prefix moves nobody
            }
        }
    }

    /** One {@code S3E}; false if it says nothing. */
    static boolean readTeam(PacketSendEvent event, NameTags tags) {
        WrapperPlayServerTeams teams = new WrapperPlayServerTeams(event);
        String name = teams.getTeamName();
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = teams.getTeamInfo().orElse(null);
        switch (teams.getTeamMode()) {
            case CREATE:
                if (info == null) {
                    return false;
                }
                tags.createTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info), teams.getPlayers());
                return true;
            case REMOVE:
                tags.removeTeam(name);
                return true;
            case UPDATE:
                if (info == null) {
                    return false;
                }
                tags.updateTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info));
                return true;
            case ADD_ENTITIES:
                tags.addMembers(name, teams.getPlayers());
                return true;
            case REMOVE_ENTITIES:
                tags.removeMembers(name, teams.getPlayers());
                return true;
            default:
                return false;
        }
    }

    /** Sends, after the current packet, every stand label and tab name that changed. */
    private void refreshAll(PacketSendEvent event, User user, NameTags tags) {
        List<WrapperPlayServerEntityMetadata> stands = null;
        for (int slot = 0; slot < tags.tagCapacity(); slot++) {
            NameTags.Tag tag = tags.tagSlot(slot);
            if (tag != null && tags.refresh(tag, user.getName())) {
                if (stands == null) {
                    stands = new ArrayList<>();
                }
                stands.add(new WrapperPlayServerEntityMetadata(tag.standId, NameStands.standLabel(tag)));
            }
        }
        List<WrapperPlayServerPlayerInfo.PlayerData> tab = null;
        for (UUID uuid : tags.tabEntries()) {
            String label = tags.tabLabelToSend(uuid);
            if (label != null) {
                if (tab == null) {
                    tab = new ArrayList<>();
                }
                tab.add(texts.entry(uuid, tags.alias(tags.realName(uuid)), label));
            }
        }
        if (stands == null && tab == null) {
            return;
        }
        List<WrapperPlayServerEntityMetadata> standPackets = stands;
        List<WrapperPlayServerPlayerInfo.PlayerData> tabEntries = tab;
        event.getTasksAfterSend().add(() -> {
            if (standPackets != null) {
                for (WrapperPlayServerEntityMetadata p : standPackets) {
                    user.sendPacketSilently(p);
                }
            }
            if (tabEntries != null) {
                user.sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME, tabEntries));
            }
        });
    }

    private static String legacy(LegacyComponent text) {
        return text == null ? "" : text.getLegacy();
    }

    private static NameTags.Visibility visibility(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.NameTagVisibility v = info.getTagVisibility();
        return v == null ? NameTags.Visibility.ALWAYS : NameTags.Visibility.of(v.getId());
    }

    private static boolean seeFriendlyInvisibles(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.OptionData o = info.getOptionData();
        return o != null && (o.getByteValue() & 0x02) != 0;
    }
}
