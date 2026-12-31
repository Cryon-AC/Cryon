package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClickWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPluginMessage;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;

import java.util.concurrent.ConcurrentHashMap;

/**
 * What a client sends before its session exists: the server's PLAY handler takes packets from the moment the login ends,
 * the session starts in {@code PlayerJoinEvent}. Crasher judges what it can without one: at most
 * {@link CrasherChecks#BEFORE_JOIN_PACKETS} packets (chat and tab completion within CrasherE's bursts), no window click
 * the client never sends, no book edit or sign update (the client is not in the world yet). Counted, and reported when
 * the session starts. Network threads.
 */
final class BeforeJoin {

    /** Connections that logged in and have no session yet; removed at the first packet with one. */
    private final ConcurrentHashMap<User, Sent> sent = new ConcurrentHashMap<>();

    private static final class Sent {
        private int packets;
        private int chats;
        private int tabs;
        private int flood;
        private int invalid;
    }

    void loggedIn(User user) {
        sent.putIfAbsent(user, new Sent());
    }

    void left(User user) {
        sent.remove(user);
    }

    /** The rule that a packet of a client without a session fails (CrasherA or B), or null. */
    CheckType failed(PacketReceiveEvent event, PacketTypeCommon type) {
        Sent s = !(type instanceof PacketType.Play.Client) || sent.isEmpty() ? null : sent.get(event.getUser());
        if (s == null) {
            return null;
        }
        synchronized (s) {
            s.packets++;
            if (type == PacketType.Play.Client.CHAT_MESSAGE) {
                s.chats++;
            } else if (type == PacketType.Play.Client.TAB_COMPLETE) {
                s.tabs++;
            }
            if (s.packets > CrasherChecks.BEFORE_JOIN_PACKETS || s.chats > CrasherChecks.BEFORE_JOIN_CHATS
                    || s.tabs > CrasherChecks.BEFORE_JOIN_TABS) {
                s.flood++;
                return CheckType.CRASHER_A;
            }
            if (invalid(event, type)) {
                s.invalid++;
                return CheckType.CRASHER_B;
            }
            return null;
        }
    }

    private static boolean invalid(PacketReceiveEvent event, PacketTypeCommon type) {
        if (type == PacketType.Play.Client.CLICK_WINDOW) {
            WrapperPlayClientClickWindow click = new WrapperPlayClientClickWindow(event);
            return !CrasherChecks.validClick(click.getSlot(), click.getButton(), click.getWindowClickType().ordinal());
        }
        return type == PacketType.Play.Client.UPDATE_SIGN || type == PacketType.Play.Client.PLUGIN_MESSAGE
                && BookPayloads.isBook(new WrapperPlayClientPluginMessage(event).getChannelName());
    }

    /** The first packet with a session. */
    void handOver(Session session) {
        Sent s = sent.isEmpty() ? null : sent.remove(session.user());
        CrasherChecks crasher = s == null ? null : session.check(CrasherChecks.class);
        if (crasher != null && (s.flood > 0 || s.invalid > 0)) {
            crasher.onBeforeJoin(session.context(), s.flood, s.invalid);
        }
    }
}
