package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a 1.20.2+ client says while it is configured reaches every session of its connection, once each. */
class ClientMessagesTest {

    private static final ClientVersion RELEASE = ClientVersion.getById(Protocols.V1_21_11);

    private final List<String> heard = new ArrayList<>();
    /** The proxy's own channel is the one that is told on without a check. */
    private final ClientMessages messages = new ClientMessages((name, summary) -> { },
            (session, data) -> heard.add(new String(data, StandardCharsets.UTF_8)));
    private EmbeddedChannel channel;
    private User user;
    private ServerEngine engine;

    @BeforeEach
    void connect() {
        PacketEventsForTests.install();
        ModernWire.Api.install(RELEASE.toServerVersion());
        engine = new ModernWire.Engine(Protocols.V1_21_11);
        channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        user = new User(channel, ConnectionState.CONFIGURATION, RELEASE,
                new UserProfile(new UUID(1L, 2L), "configured"));
    }

    @Test
    void everySessionHearsItOnce() {
        says("one");
        settings(12);
        assertTrue(heard.isEmpty(), "no session yet");
        Session first = join();
        messages.handOver(first);
        messages.handOver(first);
        assertEquals(List.of("one"), heard);
        assertEquals("en_us", first.settingsLocale());

        Session second = join(); // the server configured the client again: it says nothing now
        messages.handOver(second);
        assertEquals(List.of("one", "one"), heard);
        assertEquals("en_us", second.settingsLocale());
    }

    @Test
    void aClientThatLeftIsForgotten() {
        says("one");
        messages.forget(user);
        messages.handOver(join());
        assertTrue(heard.isEmpty());
    }

    @Test
    void aFloodBeforeTheJoinIsBounded() {
        for (int i = 0; i < 100; i++) {
            says("n" + i);
        }
        messages.handOver(join());
        assertEquals(16, heard.size());
        assertEquals("n0", heard.get(0));
    }

    @Test
    void anotherPacketIsNotRead() {
        assertFalse(receive(PacketType.Configuration.Client.KEEP_ALIVE, b -> b.writeLong(1L)));
    }

    private Session join() {
        return new Session(user, true, -1, 0.0F, true, engine);
    }

    private void says(String text) {
        assertTrue(receive(PacketType.Configuration.Client.PLUGIN_MESSAGE, b -> {
            string(b, ClientVersions.VIA_DETAILS);
            b.writeBytes(text.getBytes(StandardCharsets.UTF_8));
        }));
    }

    private void settings(int view) {
        assertTrue(receive(PacketType.Configuration.Client.CLIENT_SETTINGS, b -> {
            string(b, "en_us");
            b.writeByte(view);
            ByteBufHelper.writeVarInt(b, 0);
            b.writeBoolean(true);
            b.writeByte(0x7F);
            ByteBufHelper.writeVarInt(b, 1);
            b.writeBoolean(false);
            b.writeBoolean(true);
            ByteBufHelper.writeVarInt(b, 0);
        }));
    }

    private boolean receive(PacketTypeCommon type, ModernWire.Body body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(RELEASE));
        body.write(buf);
        Received event = new Received(channel, user, buf);
        assertEquals(type, event.getPacketType());
        return messages.read(event, type, null);
    }

    private static void string(ByteBuf out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ByteBufHelper.writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static final class Received extends PacketReceiveEvent {
        Received(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
        }
    }
}
