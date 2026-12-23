package com.rajozost.anticheat.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A modern server's teleports are matched by the id the client confirms: 1.21.11's {@code handleMovePlayer} sends
 * {@code ACCEPT_TELEPORTATION} and its position right after it, wherever it stands then.
 */
class TeleportIdTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "modern");
    private final List<Long> ticks = new ArrayList<>();

    TeleportIdTest() {
        ctx.serverVersion(0, 774);
        ctx.clientVersion(0, 774);
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
    }

    private void teleport(int id, double x, int flags) {
        ctx.serverTeleport(0, id, x, 64, 0, 0, 0, 0, 0F, 0F, flags);
    }

    private void position(long nanos, double x, boolean onGround) {
        ctx.clientFlying(nanos, true, x, 64, 0, true, 0F, 0F, onGround);
    }

    @Test
    void thePositionAfterTheConfirmationIsTheAnswerAndNoTick() {
        teleport(1, 5, 0);
        position(1, 5, false); // a tick at the same place, before the client handled the teleport
        ctx.clientTeleportConfirm(2, 1);
        position(3, 5, false);
        position(4, 5.1, true);
        assertEquals(Arrays.asList(1L, 4L), ticks);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(0, ctx.unknownTeleportConfirms());
    }

    @Test
    void aRelativeTeleportIsAnsweredWhereverTheClientStands() {
        teleport(1, 0, PlayerContext.RELATIVE_YAW | 0x07); // x, y, z and yaw relative
        ctx.clientTeleportConfirm(1, 1);
        position(2, 123.456, false);
        assertEquals(Collections.emptyList(), ticks);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(123.456, ctx.self().x());
    }

    @Test
    void aPlaceTheTeleportDidNotPutTheClientAtIsATick() {
        teleport(1, 5, 0);
        ctx.clientTeleportConfirm(1, 1);
        position(2, 5.0001, false);
        assertEquals(Collections.singletonList(2L), ticks);
        assertEquals(0, ctx.teleportAnswers());
        assertEquals(1, ctx.unansweredTeleports());

        // Relative: from where it last said it was.
        teleport(2, 3, 0x01);
        ctx.clientTeleportConfirm(3, 2);
        position(4, 9, false);
        assertEquals(Arrays.asList(2L, 4L), ticks);
        teleport(3, 3, 0x01);
        ctx.clientTeleportConfirm(5, 3);
        position(6, 12, false);
        assertEquals(Arrays.asList(2L, 4L), ticks);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(2, ctx.unansweredTeleports());
    }

    /** From 1.21.2 on the motion has its own relative axes, and a teleport may add to it. */
    @Test
    void theMotionATeleportLeaves() {
        assertEquals("0", left(0x07, 0D)); // relative coordinates say nothing of the motion
        assertEquals("5", left(0x05 << 5, 0D));
        assertEquals("unknown", left(0x07 << 5, 0.5D));
        assertEquals("unknown", left(0x07 << 5 | 1 << 8, 0D)); // turned with the head
        assertEquals("7", left(0x07 << 5, 0D));
    }

    /** What the tick after the teleport starts with: the axes that kept their motion. */
    private String left(int flags, double motion) {
        String[] out = new String[1];
        PlayerContext.TickListener listener = (p, nanos) ->
                out[0] = p.teleportMotionUnknown() ? "unknown" : Integer.toString(p.teleportAnswerKeeps());
        ctx.addTickListener(listener);
        int id = (int) ctx.teleportAnswers() + 1;
        ctx.serverTeleport(0, id, 0, (flags & 2) != 0 ? 0 : 64, 0, motion, 0, 0, 0F, 0F, flags);
        ctx.clientTeleportConfirm(id * 10, id);
        position(id * 10 + 1, 0, false);
        assertEquals(id, ctx.teleportAnswers());
        position(id * 10 + 2, 0, true);
        return out[0];
    }

    @Test
    void severalTeleportsToOnePlaceAreAnsweredOneByOne() {
        for (int id = 1; id <= 3; id++) {
            teleport(id, 5, 0);
        }
        for (int id = 1; id <= 3; id++) {
            ctx.clientTeleportConfirm(id, id);
            position(id, 5, false);
        }
        assertEquals(Collections.emptyList(), ticks);
        assertEquals(3, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
    }

    @Test
    void theJoinTeleportWasWrittenBeforeTheSession() {
        ctx.clientTeleportConfirm(1, 1);
        position(2, 5, false);
        assertEquals(Collections.emptyList(), ticks);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.unknownTeleportConfirms());
    }

    @Test
    void aSpawnPluginsTeleportFollowsTheJoinTeleport() {
        teleport(2, 7, 0); // from the join event; the join's own teleport (1) went out before it
        ctx.clientTeleportConfirm(1, 1);
        position(2, 5, false);
        ctx.clientTeleportConfirm(3, 2);
        position(4, 7, false);
        assertEquals(Collections.emptyList(), ticks);
        assertEquals(2, ctx.teleportAnswers());
        assertEquals(0, ctx.unknownTeleportConfirms());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void madeUpConfirmationsHideNoTick() {
        ctx.clientTeleportConfirm(1, 1);
        position(2, 5, false);
        for (int i = 0; i < 20; i++) {
            ctx.clientTeleportConfirm(3 + i, 1000 + i);
            position(3 + i, 5 + i, false);
        }
        assertEquals(20, ticks.size());
        assertEquals(20, ctx.unknownTeleportConfirms());
    }

    @Test
    void aSkippedTeleportAndOneWithoutAnAnswerCountAsUnanswered() {
        teleport(1, 5, 0);
        teleport(2, 6, 0);
        ctx.clientTeleportConfirm(1, 2); // never confirmed 1
        position(2, 6, true); // on the ground: not what the handler sends
        assertEquals(Collections.singletonList(2L), ticks);
        assertEquals(0, ctx.teleportAnswers());
        assertEquals(2, ctx.unansweredTeleports());
        assertEquals(0, ctx.pendingTeleports());
    }

    @Test
    void aTeleportNeverConfirmedIsGivenUpAfterTheNextPing() {
        teleport(1, 5, 0);
        ctx.serverTransaction(0, 0, (short) -1, false);
        position(1, 9, true);
        ctx.clientTransaction(2, 0, (short) -1, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(1, ctx.unansweredTeleports());
    }
}
