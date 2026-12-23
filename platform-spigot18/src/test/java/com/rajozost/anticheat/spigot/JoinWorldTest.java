package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** #190: the world of the join, which goes out before the session exists. */
class JoinWorldTest {
    private final User user = user();

    private static User user() {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        return new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY,
                ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "joiner"));
    }

    private Session session(boolean judged) {
        Session session = new Session(user, false, -1, 0.0F, new LegacyEngine());
        if (judged) {
            session.register(new PredictionChecks(CheckConfig::defaults, v -> { }));
        }
        return session;
    }

    /** Far from every chunk, once the client has answered the first transaction. */
    private static int farColumn(Session session) {
        return session.blockSync().column(100_000, 0, session.context().latency().sentSequence() + 1);
    }

    @Test
    void aColumnNeverSentIsEmptyFromTheJoinOn() {
        Session session = session(true);
        assertEquals(BlockSync.COLUMN_UNKNOWN, farColumn(session));
        InboundBridge.followJoin(session, false);
        assertEquals(BlockSync.COLUMN_EMPTY, farColumn(session));
    }

    @Test
    void aWorldThatMayHoldChunksUnseenIsNotFollowed() {
        Session sent = session(true);
        InboundBridge.followJoin(sent, true);
        assertEquals(BlockSync.COLUMN_UNKNOWN, farColumn(sent));
        Session reloaded = session(true);
        reloaded.startedLate(true);
        InboundBridge.followJoin(reloaded, false);
        assertEquals(BlockSync.COLUMN_UNKNOWN, farColumn(reloaded));
        Session notJudged = session(false);
        InboundBridge.followJoin(notJudged, false);
        assertEquals(BlockSync.COLUMN_UNKNOWN, farColumn(notJudged));
    }

    @Test
    void aChunkBeforeTheSessionIsRememberedOnce() {
        SessionRegistry sessions = new SessionRegistry(null);
        assertFalse(sessions.takeChunkUnseen(user));
        sessions.chunkUnseen(user);
        assertTrue(sessions.takeChunkUnseen(user));
        assertFalse(sessions.takeChunkUnseen(user));
    }
}
