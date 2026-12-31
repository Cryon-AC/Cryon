package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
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

    /** On a modern server a 1.8 client is read on its own side from its login on, any other on the server's. */
    @Test
    void a18ClientOfAModernServerHasItsOwnUser() {
        ServerEngine old = new LegacyEngine();
        sessions.engine(new ModernWire.Engine(Protocols.V1_21_11) {
            @Override
            public ServerEngine forClient(int client) {
                return client == Protocols.V1_8 ? old : this;
            }
        });
        List<WireUser> loggedIn = new ArrayList<>();
        sessions.onLogin(loggedIn::add);
        sessions.loggedIn(new User(channel, ConnectionState.PLAY, ClientVersion.V_1_21_11, user.getProfile()));
        assertTrue(loggedIn.isEmpty());
        sessions.loggedIn(user);
        WireUser wire = loggedIn.get(0);
        assertSame(user, wire.joined);
        assertSame(wire, sessions.wire(user), "the join's session is of the same one");
        Session session = new Session(wire, false, -1, 0.0F, true, old);
        sessions.register(wire, session);
        assertNull(sessions.get(user), "the bridges of the server's side find none");
        sessions.chunkUnseen(user);
        assertFalse(sessions.takeChunkUnseen(user));
        channel.close();
        sessions.register(wire, session);
        assertTrue(sessions.all().isEmpty());
        assertNotSame(wire, sessions.wire(user));
    }
}
