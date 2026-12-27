package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SessionRegistryTest {
    private static final UUID ID = new UUID(1L, 2L);

    private final EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
    private final User user = new User(channel, ConnectionState.PLAY, ClientVersion.V_1_8,
            new UserProfile(ID, "joiner"));
    private final SessionRegistry sessions = new SessionRegistry(null);

    @BeforeAll
    static void api() {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
    }

    private Session session() {
        return new Session(user, false, -1, 0.0F, false, new LegacyEngine());
    }

    @Test
    void anOpenConnectionIsFoundByUserIdAndName() {
        Session session = session();
        sessions.register(user, session);
        assertSame(session, sessions.get(user));
        assertSame(session, sessions.get(ID));
        assertSame(session, sessions.named("joiner"));
    }

    /** The join runs on the main thread: the connection can close, and be forgotten, just before the session is added. */
    @Test
    void aConnectionThatClosedDuringTheJoinLeavesNoSession() {
        List<Session> removed = new ArrayList<>();
        sessions.onRemove(removed::add);
        Session session = session();
        channel.close();
        sessions.register(user, session);
        assertTrue(sessions.all().isEmpty());
        assertNull(sessions.get(ID));
        assertNull(sessions.named("joiner"));
        assertEquals(1, removed.size());
    }
}
