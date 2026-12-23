package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The rotations a modern server sets without a teleport (1.21.2+): {@code handleRotatePlayer} answers each at once with a
 * look packet, on the ground false, which is no tick of the client.
 */
class ServerRotationTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "modern");
    private final List<Long> ticks = new ArrayList<>();
    private short id;

    private void join(int protocol) {
        ctx.serverVersion(0, Protocols.V1_21_11);
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ping();
        pong(id);
    }

    private void ping() {
        ctx.serverTransaction(0, 0, --id, false);
    }

    private void pong(short answered) {
        ctx.clientTransaction(0, 0, answered, true);
    }

    private void look(long nanos, float yaw, float pitch, boolean onGround) {
        ctx.clientFlying(nanos, false, 0, 0, 0, true, yaw, pitch, onGround);
    }

    @Test
    void itsAnswerIsNoTick() {
        join(Protocols.V1_21_11);
        ctx.serverRotation(0, 90F, 100F, 0);
        ping();
        look(1, 90F, 45F, false); // a tick in the air
        look(2, 90F, 90F, false); // Entity.setXRot clamps the pitch
        pong(id);
        look(3, 90F, 90F, false); // the next tick reports the turn again
        assertEquals(Arrays.asList(1L, 3L), ticks);
        assertEquals(1, ctx.packetAnswers());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void aRelativeOneIsToldByItsShape() {
        join(Protocols.V1_21_11);
        ctx.serverRotation(0, 10F, -5F, PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
        ping();
        look(1, 33F, 7F, true); // on the ground: a tick
        look(2, 43F, 2F, false);
        assertEquals(Collections.singletonList(1L), ticks);
        assertEquals(1, ctx.packetAnswers());
    }

    /** The answer comes after the one to the ping written before the rotation. */
    @Test
    void aTickBeforeItArrivedIsNoAnswer() {
        join(Protocols.V1_21_11);
        ping();
        ctx.serverRotation(0, 90F, 0F, 0);
        look(1, 90F, 0F, false);
        assertEquals(Collections.singletonList(1L), ticks);
        assertEquals(0, ctx.packetAnswers());
        pong(id);
        look(2, 90F, 0F, false);
        assertEquals(Collections.singletonList(1L), ticks);
    }

    @Test
    void anIgnoredOneCountsOnceTheNextPingIsAnswered() {
        join(Protocols.V1_21_11);
        ctx.serverRotation(0, 90F, 0F, 0);
        ping();
        look(1, 0F, 0F, false);
        pong(id);
        assertEquals(1, ctx.unansweredTeleports());
        look(2, 90F, 0F, false);
        assertEquals(Arrays.asList(1L, 2L), ticks);
    }

    /** An older client's translator turns it into a teleport: an answer has a position, and none is no evidence. */
    @Test
    void anOlderClientMayAnswerWithAPosition() {
        join(Protocols.V1_21);
        ctx.serverRotation(0, 90F, 0F, 0);
        ping();
        ctx.clientFlying(1, true, 5, 64, 5, true, 90F, 0F, false);
        ctx.serverRotation(0, 90F, 0F, 0);
        ping();
        pong(id);
        assertEquals(Collections.emptyList(), ticks);
        assertEquals(0, ctx.unansweredTeleports());
    }

    /** ViaBackwards answers for a client before 1.21.2 as the rotation passes it: no word of the client. */
    @Test
    void theTranslatorsOwnAnswerIsNothingOfTheClient() {
        join(Protocols.V1_20);
        look(1, 10F, 5F, true);
        ctx.serverRotation(1, 90F, 30F, 0);
        look(1, 90F, 30F, false);
        ping();
        assertEquals(10F, ctx.self().yaw());
        assertEquals(5F, ctx.self().pitch());
        look(2, 90F, 30.000002F, true); // it looked at the point: a tick of its own
        assertEquals(Arrays.asList(1L, 2L), ticks);
        assertEquals(0, ctx.packetAnswers());
        pong(id);
        assertEquals(0, ctx.unansweredTeleports());
    }

    /** {@code ClientboundPlayerLookAtPacket}: the client turns and sends nothing for it. */
    @Test
    void aPointToLookAtIsNotAnswered() {
        join(Protocols.V1_21_11);
        ctx.serverRotation(0, 0F, 0F, ConnectionEvents.ROTATION_LOOK_AT);
        ping();
        look(1, 0F, 0F, false);
        pong(id);
        assertEquals(Collections.singletonList(1L), ticks);
        assertEquals(0, ctx.unansweredTeleports());
    }

    /** More rotations than are kept: the oldest are forgotten, no evidence. */
    @Test
    void theirNumberIsBounded() {
        join(Protocols.V1_21_11);
        for (int i = 0; i < 100; i++) {
            ctx.serverRotation(0, i, 0F, 0);
        }
        ping();
        for (int i = 84; i < 100; i++) {
            look(i, i, 0F, false);
        }
        assertEquals(Collections.emptyList(), ticks);
        pong(id);
        assertEquals(0, ctx.unansweredTeleports());
    }
}
