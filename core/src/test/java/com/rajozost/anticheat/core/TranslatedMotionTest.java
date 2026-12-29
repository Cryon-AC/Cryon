package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The motion a client gets from a server of another release, through ViaVersion 5.13 or ViaBackwards. */
class TranslatedMotionTest {

    private static final double X = 0.123456789D;
    private static final double Y = 0.385D;
    private static final double Z = -0.2D;
    private static final int KEEP_ALL = 7 << 5;
    private static final int KEEP_X = 1 << 5;

    private final List<String> got = new ArrayList<>();
    private final List<Float> ticks = new ArrayList<>();

    private PlayerContext player(int client, int server) {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "p");
        player.serverVersion(0L, server);
        player.clientVersion(0L, client);
        player.serverJoinGame(0L, 7);
        player.addListeners(new PlayerContext.MotionListener() {
            @Override
            public void onServerVelocity(PlayerContext p, double x, double y, double z) {
                got.add("set " + x + " " + y + " " + z);
            }

            @Override
            public void onServerExplosion(PlayerContext p, double x, double y, double z) {
                got.add("add " + x + " " + y + " " + z);
            }
        });
        player.addTickListener((p, nanos) -> ticks.add(p.self().yaw()));
        got.clear();
        return player;
    }

    private void gets(String kind, double x, double y, double z) {
        assertEquals(Collections.singletonList(kind + " " + x + " " + y + " " + z), got);
        got.clear();
    }

    private void getsLowPrecision(String kind) {
        double scale = LowPrecisionVelocity.scale(X, Y, Z);
        gets(kind, LowPrecisionVelocity.component(X, scale), LowPrecisionVelocity.component(Y, scale),
                LowPrecisionVelocity.component(Z, scale));
    }

    private static double shorts(double value) {
        return Math.round(value * 8000.0D) / 8000.0D;
    }

    @Test
    void aClientOfTheServersReleaseGetsWhatWasSent() {
        for (int release : new int[] {Protocols.V1_21, Protocols.V1_21_11, Protocols.V26_4}) {
            PlayerContext player = player(release, release);
            player.serverOwnMotion(1L, false, X, Y, Z);
            gets("set", X, Y, Z);
            player.serverOwnMotion(1L, true, X, Y, Z);
            gets("add", X, Y, Z);
        }
    }

    @Test
    void aKnockbackIsRoundedForTheClientsPacket() {
        player(Protocols.V1_21_11, Protocols.V1_21).serverOwnMotion(1L, false, X, Y, Z);
        getsLowPrecision("set");
        player(Protocols.V1_21, Protocols.V1_21_11).serverOwnMotion(1L, false, X, Y, Z);
        gets("set", shorts(X), shorts(Y), shorts(Z));
        player(Protocols.V1_21_6, Protocols.V26_3).serverOwnMotion(1L, false, 9.0D, -9.0D, 0.0D);
        gets("set", 32767 / 8000.0D, -32768 / 8000.0D, 0.0D);
    }

    @Test
    void anExplosionIsAFloatUntil1212AndRoundedFrom264() {
        player(Protocols.V1_21, Protocols.V1_21_2).serverOwnMotion(1L, true, X, Y, Z);
        gets("add", (float) X, (float) Y, (float) Z);
        player(Protocols.V1_21_2, Protocols.V26_3).serverOwnMotion(1L, true, X, Y, Z);
        gets("add", X, Y, Z);
        player(Protocols.V26_4, Protocols.V26_3).serverOwnMotion(1L, true, X, Y, Z);
        getsLowPrecision("add");
    }

    @Test
    void aTeleportsMotionComesInAPacketOfItsOwnBefore1212() {
        PlayerContext player = player(Protocols.V1_21, Protocols.V1_21_4);
        player.serverTeleport(1L, 1, 5.0D, 64.0D, 0.0D, X, Y, Z, 0.0F, 0.0F, 0);
        gets("set", shorts(X), shorts(Y), shorts(Z));
        player.serverTeleport(1L, 2, 5.0D, 64.0D, 0.0D, X, Y, Z, 0.0F, 0.0F, KEEP_ALL);
        gets("add", (float) X, (float) Y, (float) Z);
        player.serverTeleport(1L, 3, 5.0D, 64.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, KEEP_ALL);
        player.serverTeleport(1L, 4, 5.0D, 64.0D, 0.0D, X, Y, Z, 0.0F, 0.0F, KEEP_X); // ViaBackwards gives up
        player(Protocols.V1_21_4, Protocols.V1_21_2).serverTeleport(1L, 1, 5.0D, 64.0D, 0.0D, X, Y, Z, 0.0F, 0.0F, 0);
        assertEquals(Collections.emptyList(), got);
    }

    /** {@code PLAYER_ROTATION}: ViaBackwards answers for a client that has no such packet, while it is being sent. */
    @Test
    void theTranslatorsAnswerToARotationIsNoTick() {
        PlayerContext player = player(Protocols.V1_21, Protocols.V1_21_4);
        player.clientFlying(1L, true, 0.0D, 64.0D, 0.0D, true, 10.0F, 0.0F, false);
        player.serverRotation(2L, 90.0F, 20.0F, 0);
        player.clientFlying(2L, false, 0.0D, 0.0D, 0.0D, true, 90.0F, 20.0F, false);
        assertEquals(Collections.singletonList(10.0F), ticks);
        player.clientFlying(3L, true, 0.1D, 64.0D, 0.0D, false, 0.0F, 0.0F, false);
        player.clientFlying(4L, false, 0.0D, 0.0D, 0.0D, true, 90.0F, 20.0F, false);
        assertEquals(Arrays.asList(10.0F, 10.0F, 90.0F), ticks);
    }

    @Test
    void attributesThatTheClientDoesNotHaveAreNotSentToIt() {
        for (int client : new int[] {Protocols.V1_21_11, Protocols.V26_2}) {
            PlayerContext player = player(client, Protocols.V26_3);
            player.serverEntityAttribute(1L, 7, ConnectionEvents.ATTRIBUTE_FRICTION, 0.5D);
            player.serverEntityAttribute(1L, 7, ConnectionEvents.ATTRIBUTE_GRAVITY, 0.5D);
            assertEquals(client == Protocols.V26_2 ? 0.5D : 1.0D,
                    player.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_FRICTION).latest());
            assertEquals(0.5D, player.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).latest());
        }
    }
}
