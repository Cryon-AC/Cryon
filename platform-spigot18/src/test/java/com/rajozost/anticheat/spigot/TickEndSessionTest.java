package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.ViaSettings;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A 1.21.2+ client's tick ends on a 1.8.8 server, behind a ViaVersion that ends the ticks itself (5.13+) or drops them. */
class TickEndSessionTest {

    private static final long TICK = 50_000_000L;

    private final List<Boolean> ticks = new ArrayList<>();
    private long now = TICK;

    private Session session(boolean viaTickEnd, int settings) {
        Session session = unjoined(viaTickEnd, settings);
        session.sink().serverJoinGame(now, 1);
        return session;
    }

    private Session unjoined(boolean viaTickEnd, int settings) {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        User user = new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY,
                ClientVersion.V_1_21_4, new UserProfile(new UUID(1L, 2L), "joiner"));
        Session session = new Session(user, viaTickEnd, settings, 0.0F, true, new LegacyEngine());
        session.context().addTickListener((p, nanos) -> ticks.add(p.tickStatusOnly()));
        return session;
    }

    private void end(Session session) {
        session.clientTicks.clientTickDone(now);
        now += TICK;
    }

    private void move(Session session, double x) {
        session.sink().clientFlying(now, true, x, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
    }

    /** ViaVersion before 5.13: every tick is one tick, also those that sent nothing. */
    @Test
    void anOldViaVersionsClientTicksEveryTick() {
        Session session = session(false, ViaSettings.DEFAULTS);
        PlayerContext ctx = session.context();
        assertTrue(ctx.skipsTicks());
        end(session);
        assertFalse(ctx.skipsTicks());
        assertTrue(ctx.ends().read());
        assertEquals(1, ticks.size());
        move(session, 0.5D);
        end(session);
        end(session);
        end(session);
        assertEquals(Arrays.asList(true, false, true, true).toString(), ticks.toString());
    }

    /** ViaVersion 5.13+ takes a teleport's answer for the movement of the tick after it. */
    @Test
    void theTickBehindATeleportAnswerIsSeen() {
        Session session = session(true, ViaSettings.DEFAULTS);
        PlayerContext ctx = session.context();
        ctx.clientFlying(now, false, 0, 0, 0, false, 0, 0, true); // ViaVersion's own for the first tick
        end(session);
        assertEquals(1, ticks.size());
        ctx.serverPlayerPosLook(now, 3.5D, 64.0D, 0.5D, 10.0F, 0.0F, 0);
        ctx.clientFlying(now, true, 3.5D, 64.0D, 0.5D, true, 10.0F, 0.0F, false);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(1, ticks.size());
        end(session);
        assertEquals(2, ticks.size());
        assertFalse(ctx.answersHideTicks());
    }

    /** The answer says that it is off the ground, whatever it stands on; one that stands still has nothing to correct. */
    @Test
    void itStandsWhereATeleportLeftIt() {
        Session session = session(true, ViaSettings.DEFAULTS);
        PlayerContext ctx = session.context();
        List<Boolean> ground = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ground.add(p.self().onGround()));
        move(session, 0.5D);
        end(session);
        ctx.serverPlayerPosLook(now, 0.5D, 64.0D, 0.5D, 10.0F, 0.0F, 0);
        ctx.clientFlying(now, true, 0.5D, 64.0D, 0.5D, true, 10.0F, 0.0F, false);
        end(session);
        end(session);
        assertEquals(Arrays.asList(true, true, true).toString(), ground.toString());
        assertEquals(Arrays.asList(false, true, true).toString(), ticks.toString());
    }

    /** ViaVersion's idle packets may arrive here: they come on a clock of their own, so the client stays one that skips. */
    @Test
    void withViaVersionsIdlePacketsNothingChanges() {
        Session session = session(false, ViaSettings.DEFAULTS & ~ViaSettings.NMS_PLAYER_TICKING);
        end(session);
        end(session);
        assertTrue(session.context().skipsTicks());
        assertFalse(session.context().ends().read());
        assertEquals(0, ticks.size());
    }

    /** ViaVersion drops a dead player's movement after a while: its ticks do not count, as before. */
    @Test
    void aDeadPlayersTicksAreLeftOut() {
        Session session = session(true, ViaSettings.DEFAULTS);
        end(session);
        session.context().serverHealth(now, 0.0F, 20);
        now += 20 * TICK;
        end(session);
        assertEquals(1, ticks.size());
    }

    /** A position held for a use that never came is the tick's movement. */
    @Test
    void aHeldPacketEndsItsTickFirst() {
        Session session = session(true, ViaSettings.DEFAULTS);
        move(session, 0.5D);
        end(session);
        assertTrue(session.held.offerUse(now, 0.5D, 64.0D, 0.5D, 20.0F, 0.0F, true));
        assertEquals(1, ticks.size());
        end(session);
        assertEquals(Arrays.asList(false, false).toString(), ticks.toString());
    }

    /** The first tick can end before the login's own task has told of the join. */
    @Test
    void theJoinComesBeforeTheFirstTick() {
        Session session = unjoined(false, ViaSettings.DEFAULTS);
        session.entityId = 7;
        int[] own = {0};
        session.context().addTickListener((p, nanos) -> own[0] = p.selfEntityId());
        end(session);
        assertEquals(1, ticks.size());
        assertEquals(7, own[0]);
    }
}
