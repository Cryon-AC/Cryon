package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import com.rajozost.anticheat.core.shield.DrawnScores;
import com.rajozost.anticheat.core.shield.HiddenScores;

import java.util.Optional;
import java.util.UUID;

/**
 * The scores part of {@link EspShield}, for a viewer who knows the others under made-up names: what goes out under the real
 * names ({@link HiddenScores}), and what the client draws of it ({@link DrawnScores}). Viewer's network thread.
 */
final class ScoreShield {

    private final SessionRegistry sessions;
    private final TabNames texts;

    ScoreShield(SessionRegistry sessions, TabNames texts) {
        this.sessions = sessions;
        this.texts = texts;
    }

    static boolean isScoreboard(PacketTypeCommon type) {
        return type == PacketType.Play.Server.UPDATE_SCORE || type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE
                || type == PacketType.Play.Server.DISPLAY_SCOREBOARD;
    }

    void packet(PacketSendEvent event, User viewer, ShieldView view, PacketTypeCommon type, boolean hide) {
        HiddenScores scores = view.scores;
        DrawnScores drawn = view.drawn;
        if (type == PacketType.Play.Server.UPDATE_SCORE) {
            // The one that comes often (a sidebar that counts): read only where an objective is in no sidebar.
            if (scores.any() || drawn.any()) {
                score(event, viewer, view, hide);
            }
        } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
            WrapperPlayServerScoreboardObjective o = new WrapperPlayServerScoreboardObjective(event);
            boolean hearts = o.getRenderType() == WrapperPlayServerScoreboardObjective.RenderType.HEARTS;
            switch (o.getMode()) {
                case CREATE:
                    scores.created(o.getName(), hearts);
                    drawn.created(o.getName(), texts.title(o));
                    break;
                case REMOVE:
                    scores.removed(o.getName());
                    drawn.removed(o.getName());
                    NameStands.lines(event, viewer, view.tags, drawn, null);
                    break;
                default:
                    scores.updated(o.getName(), hearts, hide, after(event, viewer));
                    drawn.updated(o.getName(), texts.title(o));
                    NameStands.lines(event, viewer, view.tags, drawn, null);
                    break;
            }
        } else {
            WrapperPlayServerDisplayScoreboard d = new WrapperPlayServerDisplayScoreboard(event);
            scores.displayed(d.getPosition(), d.getScoreName(), hide, after(event, viewer));
            drawn.displayed(d.getPosition(), d.getScoreName());
            NameStands.lines(event, viewer, view.tags, drawn, null);
            if (d.getPosition() == DrawnScores.LIST) {
                for (UUID uuid : view.tags.tabEntries()) {
                    String real = view.tags.realName(uuid);
                    joined(event, viewer, view, real, view.tags.alias(real));
                }
            }
        }
    }

    private void score(PacketSendEvent event, User viewer, ShieldView view, boolean hide) {
        WrapperPlayServerUpdateScore packet = new WrapperPlayServerUpdateScore(event);
        String owner = packet.getEntityName();
        if (packet.getAction() == WrapperPlayServerUpdateScore.Action.REMOVE_ITEM) {
            removed(event, viewer, view, packet.getObjectiveName(), owner);
            return;
        }
        if (owner.equals(viewer.getName()) || !packet.getValue().isPresent()) {
            return;
        }
        // Only another player who is on: the viewer's own score is drawn, and so are NPCs and lines of text.
        boolean other = sessions.named(owner) != null;
        int value = packet.getValue().get();
        String objective = packet.getObjectiveName();
        draw(event, viewer, view, objective, owner, value, other);
        switch (other ? view.scores.score(objective, owner, value, hide) : HiddenScores.Verdict.PASS) {
            case FAKE:
                packet.setValue(Optional.of(HiddenScores.FAKE_SCORE));
                event.markForReEncode(true);
                break;
            case DROP:
                event.setCancelled(true);
                break;
            default:
                break;
        }
    }

    /** The score where the client looks for it: under the made-up name in the tab list, and on the line's stand. */
    private static void draw(PacketSendEvent event, User viewer, ShieldView view, String objective, String owner,
                             int value, boolean online) {
        view.drawn.score(objective, owner, value, online);
        String alias = view.tags.alias(owner);
        if (alias == null) {
            return;
        }
        if (objective.equals(view.drawn.list())) {
            after(event, viewer).score(objective, alias, value);
        }
        if (objective.equals(view.drawn.belowName())) {
            NameStands.lines(event, viewer, view.tags, view.drawn, owner);
        }
    }

    private static void removed(PacketSendEvent event, User viewer, ShieldView view, String objective, String owner) {
        view.scores.scoreRemoved(objective, owner);
        view.drawn.scoreRemoved(objective, owner);
        String alias = view.tags.alias(owner);
        if (alias != null) {
            String of = objective == null ? "" : objective;
            event.getTasksAfterSend().add(() -> viewer.sendPacketSilently(removal(of, alias)));
            NameStands.lines(event, viewer, view.tags, view.drawn, owner);
        }
    }

    /** {@code real} is in the tab list as {@code alias}: with its score, if there is one. */
    void joined(PacketSendEvent event, User viewer, ShieldView view, String real, String alias) {
        Integer value = view.drawn.inList(real);
        if (value != null) {
            after(event, viewer).score(view.drawn.list(), alias, value);
        }
    }

    /** {@code real} has left the tab list: its made-up name never comes back. */
    void left(PacketSendEvent event, User viewer, ShieldView view, String real) {
        if (view.drawn.inList(real) != null) {
            String alias = view.tags.alias(real);
            event.getTasksAfterSend().add(() -> viewer.sendPacketSilently(removal("", alias)));
        }
        view.scores.left(real);
        view.drawn.left(real);
    }

    /** Sends scores behind the current packet, in order. */
    private static HiddenScores.Sink after(PacketSendEvent event, User user) {
        return (objective, owner, value) ->
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(score(objective, owner, value)));
    }

    static WrapperPlayServerUpdateScore score(String objective, String owner, int value) {
        return new WrapperPlayServerUpdateScore(owner, WrapperPlayServerUpdateScore.Action.CREATE_OR_UPDATE_ITEM,
                objective, Optional.of(value));
    }

    private static WrapperPlayServerUpdateScore removal(String objective, String owner) {
        return new WrapperPlayServerUpdateScore(owner, WrapperPlayServerUpdateScore.Action.REMOVE_ITEM, objective,
                Optional.empty());
    }
}
