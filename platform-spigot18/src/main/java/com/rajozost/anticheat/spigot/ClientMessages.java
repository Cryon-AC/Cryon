package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.common.client.WrapperCommonClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.common.client.WrapperCommonClientSettings;
import com.github.retrooper.packetevents.wrapper.configuration.client.WrapperConfigClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.configuration.client.WrapperConfigClientSettings;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSettings;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * What a client says about itself: its brand, its plugin channels, its settings and its answers to {@link ModProbe}, for
 * {@link ClientChecks}. A 1.8 client with Forge starts before it has joined, a 1.20.2+ one says it all then (its
 * configuration phase). A session gets that with its first packet; it is kept until the client leaves, because a modern
 * server can configure a client again and then begins a new session, to which the client says nothing. Network threads.
 */
final class ClientMessages {

    /** Of one connection, before its sessions. */
    private static final int MAX_MESSAGES = 16;
    private static final int MAX_BYTES = 1 << 16;

    private static final class Early {
        final List<Object[]> said = new ArrayList<>(4);
        int bytes;
    }

    /** Hears a joined client's name and summary when it tells its brand. */
    private final BiConsumer<String, String> log;
    /** Hears what the proxy's ViaVersion said of a client ({@link ClientVersions#VIA_DETAILS}) before it joined. */
    private final BiConsumer<Session, byte[]> details;
    private final ConcurrentHashMap<User, Early> early = new ConcurrentHashMap<>();

    ClientMessages(BiConsumer<String, String> log, BiConsumer<Session, byte[]> details) {
        this.log = log;
        this.details = details;
    }

    /** One of these packets; false: another. {@code session} null: it has not joined yet. */
    boolean read(PacketReceiveEvent event, PacketTypeCommon type, Session session) {
        Object[] said;
        if (type == PacketType.Play.Client.PLUGIN_MESSAGE) {
            said = message(new WrapperPlayClientPluginMessage(event));
        } else if (type == PacketType.Configuration.Client.PLUGIN_MESSAGE) {
            said = message(new WrapperConfigClientPluginMessage(event));
        } else if (type == PacketType.Play.Client.CLIENT_SETTINGS) {
            said = settings(new WrapperPlayClientSettings(event));
        } else if (type == PacketType.Configuration.Client.CLIENT_SETTINGS) {
            said = settings(new WrapperConfigClientSettings(event));
        } else if (type == PacketType.Play.Client.NAME_ITEM && session != null) {
            ModProbe.named(event, session);
            return true;
        } else {
            return false;
        }
        if (session != null) {
            tell(session, said);
            return true;
        }
        Early before = early.computeIfAbsent(event.getUser(), u -> new Early());
        synchronized (before) {
            int bytes = said[1] instanceof byte[] ? ((byte[]) said[1]).length : 0;
            if (before.said.size() < MAX_MESSAGES && before.bytes + bytes <= MAX_BYTES) {
                before.said.add(said);
                before.bytes += bytes;
            }
        }
        return true;
    }

    /** Before a packet of the session is read: what its client said before it joined. */
    void handOver(Session session) {
        if (session.clientHeard) {
            return;
        }
        session.clientHeard = true;
        Early before = early.get(session.user());
        if (before != null) {
            synchronized (before) {
                for (Object[] m : before.said) {
                    tell(session, m);
                }
            }
        }
    }

    void forget(User user) {
        early.remove(user);
    }

    private static Object[] message(WrapperCommonClientPluginMessage<?> message) {
        return new Object[]{channel(message.getChannelName()), message.getData()};
    }

    /** Minecraft's own channels by their 1.8 names, which {@link ClientChecks} knows. */
    private static String channel(String name) {
        switch (name) {
            case "minecraft:brand":
                return ClientChecks.BRAND;
            case "minecraft:register":
                return "REGISTER";
            case "minecraft:unregister":
                return "UNREGISTER";
            default:
                return name;
        }
    }

    private static Object[] settings(WrapperCommonClientSettings<?> settings) {
        return new Object[]{settings.getLocale(), settings.getViewDistance(),
                settings.getChatVisibility().ordinal() * 2 + (settings.isChatColors() ? 1 : 0),
                (int) settings.getSkinMask()};
    }

    private void tell(Session session, Object[] said) {
        ClientChecks client = session.check(ClientChecks.class);
        if (said.length == 4) {
            int skin = (Integer) said[3];
            session.setClientSettings((String) said[0], (Integer) said[1], (Integer) said[2], skin & 0x7F);
            if (client != null) {
                client.onSettings(session.context(), (String) said[0], (Integer) said[1], skin & 0xFF);
            }
        } else if (ClientVersions.VIA_DETAILS.equals(said[0])) {
            details.accept(session, (byte[]) said[1]);
        } else if (client != null) {
            client.onPluginMessage(session.context(), (String) said[0], (byte[]) said[1]);
            if (ClientChecks.BRAND.equals(said[0])) {
                log.accept(session.context().name(), client.summary());
            }
        }
    }
}
