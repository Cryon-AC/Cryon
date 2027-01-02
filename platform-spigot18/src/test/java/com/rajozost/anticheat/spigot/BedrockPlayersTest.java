package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.geyser.api.GeyserApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BedrockPlayersTest {

    /** A Java account, which a Bedrock player may have linked to their own. */
    private static final UUID JAVA = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    /** What Floodgate makes of an Xbox account's number. */
    private static final UUID XBOX = new UUID(0L, 2535400000000000L);

    private final List<String> warnings = new ArrayList<>();

    @BeforeAll
    static void api() {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
    }

    @AfterEach
    void nobodyOnline() {
        FloodgateApi.PLAYERS.clear();
        GeyserApi.PLAYERS.clear();
    }

    private BedrockPlayers on(boolean behindProxy, String... plugins) {
        Logger log = Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        log.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return new BedrockPlayers(log, behindProxy,
                name -> Arrays.asList(plugins).contains(name) ? getClass().getClassLoader() : null);
    }

    @Test
    void floodgateKnowsItsPlayersLinkedAccountsToo() {
        FloodgateApi.PLAYERS.add(XBOX);
        FloodgateApi.PLAYERS.add(JAVA);
        BedrockPlayers players = on(false, "floodgate");
        assertTrue(players.contains(XBOX));
        assertTrue(players.contains(JAVA));
        assertFalse(players.contains(UUID.randomUUID()));
        assertFalse(players.contains(null));
        assertFalse(on(false).contains(JAVA), "the plugin is not here");
    }

    @Test
    void geyserAloneKnowsThoseItJoined() {
        GeyserApi.PLAYERS.add(JAVA);
        assertTrue(on(false, "Geyser-Spigot").contains(JAVA));
        assertFalse(on(false, "Geyser-Spigot").contains(UUID.randomUUID()));
        assertTrue(warnings.isEmpty());
    }

    /** Without a proxy only Floodgate on this server gives one, and it says so itself. */
    @Test
    void theUuidAloneCountsBehindAProxyOnly() {
        assertTrue(on(true).contains(XBOX));
        assertTrue(on(true, "floodgate").contains(XBOX), "the proxy did not hand Floodgate's data on");
        assertFalse(on(false).contains(XBOX));
        assertFalse(on(false, "floodgate").contains(XBOX));
        assertFalse(on(true).contains(new UUID(0L, 0L)));
        assertFalse(on(true).contains(JAVA));
        assertFalse(on(true).contains(UUID.nameUUIDFromBytes(new byte[]{1})), "an offline server's");
    }

    @Test
    void aPluginThatCannotAnswerIsNamedOnce() {
        BedrockPlayers players = on(false, "Geyser-Spigot"); // the API throws: no Geyser is running
        assertFalse(players.contains(JAVA));
        assertFalse(players.contains(XBOX));
        assertEquals(1, warnings.size());
    }

    /** The owner of a linked account joins with Java as Floodgate still has their Bedrock client, which that throws out. */
    @Test
    void whoOnlySeemedToBeOneIsJudgedAMomentLater() {
        SessionRegistry sessions = new SessionRegistry(null);
        sessions.leaveOut(on(false, "floodgate")::contains);
        FloodgateApi.PLAYERS.add(JAVA);
        User java = joiner(JAVA);
        InboundBridge.open(sessions, new UserLoginEvent(java, new Object()));
        assertFalse(sessions.askAgain(java));
        assertTrue(sessions.leftOut(java));
        FloodgateApi.PLAYERS.clear();
        assertTrue(sessions.askAgain(java), "gets a session");
        assertFalse(sessions.leftOut(java));
        assertFalse(sessions.askAgain(java), "only once");
    }

    private static User joiner(UUID id) {
        return new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY,
                ClientVersion.V_1_21_11, new UserProfile(id, "joiner"));
    }

    @Test
    void aBedrockPlayerGetsNoSessionAndAnEarlierOneEnds() {
        SessionRegistry sessions = new SessionRegistry(null);
        sessions.leaveOut(on(true)::contains);
        User bedrock = joiner(XBOX);
        InboundBridge.open(sessions, new UserLoginEvent(bedrock, new Object()));
        assertNull(sessions.get(bedrock));
        assertTrue(sessions.leftOut(bedrock));

        User java = joiner(JAVA);
        assertFalse(sessions.leftOut(java));
        List<Session> ended = new ArrayList<>();
        sessions.onRemove(ended::add);
        sessions.register(java, new Session(java, false, -1, 0.0F, false, new LegacyEngine()));
        assertNotNull(sessions.get(JAVA));
        FloodgateApi.PLAYERS.add(JAVA);
        sessions.leaveOut(on(true, "floodgate")::contains);
        assertFalse(sessions.askAgain(java)); // known a moment after the join
        assertNull(sessions.get(JAVA));
        assertTrue(sessions.leftOut(java));
        assertEquals(1, ended.size());

        User gone = joiner(XBOX);
        ((EmbeddedChannel) gone.getChannel()).close();
        sessions.leaveOut(gone);
        assertFalse(sessions.leftOut(gone), "nothing is kept of a connection that closed during the join");
    }
}
