package com.rajozost.anticheat.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /**
     * Before 1.21.2 a tick that moves the client less than it reports is silent: it may stand that far from its last
     * position as it adds a relative teleport to its own.
     */
    @Test
    void aRelativeTeleportAfterASilentTickIsAnsweredFromNearTheLastPosition() {
        int[] releases = {756, 767, 774};
        double[] reports = {0.03, 2.0E-4, 0.0};
        for (int i = 0; i < releases.length; i++) {
            for (double silent : new double[] {0.9 * reports[i], 1.1 * reports[i] + 1.0E-5}) {
                PlayerContext player = new PlayerContext(UUID.randomUUID(), "modern");
                player.serverVersion(0, 774);
                player.clientVersion(0, releases[i]);
                if (reports[i] == 0.0) {
                    player.clientTickEnd(0);
                }
                player.clientFlying(1, true, 5, 64, 0, true, 0F, 0F, true);
                player.serverTeleport(1, 1, 0, 0, 1, 0, 0, 0, 0F, 0F, 0xE7);
                player.clientTeleportConfirm(2, 1);
                player.clientFlying(2, true, 5 + silent, 64, 1, true, 0F, 0F, false);
                boolean answers = silent <= reports[i];
                assertEquals(answers ? 1 : 0, player.teleportAnswers(), releases[i] + " " + silent);
                assertEquals(answers && silent > 0.0 ? 0x07 | PlayerContext.MOVED_UNSEEN : 0x07, player.teleportAnswerKeeps());
            }
        }
    }

    @Test
    void aRelativeTeleportThatIsIgnoredCounts() {
        position(1, 5, true);
        teleport(1, 3, 0x07);
        ctx.serverTransaction(2, 0, (short) -7, false);
        position(3, 5, true);
        ctx.clientTransaction(4, 0, (short) -7, true);
        assertEquals(1, ctx.unansweredTeleports());
    }

    /** Its last position tells a use's packet from a tick (UseRotations) until the client handles the teleport. */
    @Test
    void aRelativeTeleportUnderWayLeavesTheClientWhereItWas() {
        position(1, 5, true);
        ctx.clientEntityAction(1, ConnectionEvents.ACTION_START_SPRINTING);
        teleport(1, 3, 0x07);
        assertTrue(ctx.self().hasPosition());
        assertEquals(5, ctx.self().x());
        assertTrue(ctx.self().sprinting());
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
        teleport(1, 5, 0);
        ctx.clientTeleportConfirm(1, 1);
        position(2, 5, false);
        for (int i = 0; i < 20; i++) {
            ctx.clientTeleportConfirm(3 + i, 1000 + i);
            position(3 + i, 5 + i, false);
        }
        assertEquals(20, ticks.size());
        assertEquals(20, ctx.unknownTeleportConfirms());
        ctx.clientTeleportConfirm(30, 1);
        assertEquals(21, ctx.unknownTeleportConfirms(), "once more");
    }

    /** Sent before this plugin was there: a reload with players online. */
    @Test
    void whatWasOnItsWayBeforeTheSessionIsKnownToNobody() {
        ctx.clientTeleportConfirm(1, 57);
        teleport(58, 5, 0);
        ctx.clientTeleportConfirm(2, 57);
        assertEquals(0, ctx.unknownTeleportConfirms());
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

    /** A client that says yes and stays where it is: the packet is a tick like any other, judged as one. */
    @Test
    void anAnswerFromElsewhereIsNone() {
        teleport(1, 5, 0);
        ctx.clientTeleportConfirm(1, 1);
        position(2, 9, false);
        assertEquals(Collections.singletonList(2L), ticks);
        assertEquals(0, ctx.teleportAnswers());
        assertEquals(1, ctx.unansweredTeleports());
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
