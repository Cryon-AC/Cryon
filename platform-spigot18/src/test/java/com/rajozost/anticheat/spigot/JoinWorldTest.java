package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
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
        Session session = new Session(user, false, -1, 0.0F, true, new LegacyEngine());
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

    /**
     * A spawn plugin's {@code S08} left before the session began; the client answers it and sends the same position again in
     * its first tick. PacketEvents had not named the player yet when it read them: BadPacketsD and L failed once.
     */
    @Test
    void theFirstPacketsComeAfterTheJoin() {
        List<Violation> failed = new ArrayList<>();
        Session session = session(false);
        session.entityId = 7;
        session.register(new BadPacketsChecks(CheckConfig::defaults, failed::add));
        SessionRegistry sessions = new SessionRegistry(null);
        sessions.engine(new LegacyEngine());
        sessions.register(user, session);
        InboundBridge bridge = new InboundBridge(sessions, null, new FailureLog(Logger.getAnonymousLogger()));
        for (int i = 0; i < 2; i++) {
            ByteBuf buf = Unpooled.buffer();
            ByteBufHelper.writeVarInt(buf, PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION.getId(ClientVersion.V_1_8));
            buf.writeDouble(-200.5D).writeDouble(4.0D).writeDouble(-200.5D).writeFloat(135.0F).writeFloat(10.0F)
                    .writeBoolean(false);
            bridge.onPacketReceive(new Received(user, buf));
        }
        assertEquals(new ArrayList<Violation>(), failed);
        assertEquals(7, session.context().selfEntityId());
        assertTrue(session.context().self().hasPosition());
    }

    /** Without a player, as before PacketEvents' own join listener. */
    private static final class Received extends PacketReceiveEvent {
        Received(User user, Object buf) {
            super(user.getChannel(), user, null, buf, true);
        }
    }
}
