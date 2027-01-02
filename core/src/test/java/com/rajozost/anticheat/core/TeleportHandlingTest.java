package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Regression: the join teleport arrives before any transaction and must not block attack evaluation. */
class TeleportHandlingTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult.Status> statuses = new ArrayList<>();

    TeleportHandlingTest() {
        ctx.addAttackListener((p, a) -> statuses.add(a.status));
    }

    private void spawnTargetAndAttack(long t) {
        ctx.serverTransaction(t, 0, (short) -1, false);
        ctx.serverSpawnPlayer(t, 7, 32 * 2, 64 * 32, 0);
        ctx.serverTransaction(t, 0, (short) -2, false);
        ctx.clientTransaction(t + 1, 0, (short) -1, true);
        ctx.clientTransaction(t + 1, 0, (short) -2, true);
        ctx.clientFlying(t + 2, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientAttack(t + 3, 7);
        ctx.clientFlying(t + 4, false, 0, 0, 0, false, 0F, 0F, true);
    }

    @Test
    void joinTeleportBeforeAnyTransactionIsMatched() {
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, 0F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, 0F, 0F, false); // the teleport answer
        assertEquals(0, ctx.pendingTeleports());
        spawnTargetAndAttack(10);
        assertEquals(AttackResult.Status.OK, statuses.get(0));
    }

    /**
     * A 1.21.1 client turns, hits and jumps on the spot, to where an S08 on its way puts it: its tick's packet passes for
     * the answer, and the hit is aimed with the look of that packet.
     */
    @Test
    void aHitBeforeATickThatLooksLikeAnAnswerHasItsLook() {
        ctx.clientVersion(0, Protocols.V1_21);
        double[] distance = {Double.NaN};
        ctx.addAttackListener((p, a) -> distance[0] = a.minRayDistance);
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverSpawnPlayer(0, 7, 32 * 2, 64 * 32, 0);
        ctx.serverTransaction(0, 0, (short) -2, false);
        ctx.clientTransaction(1, 0, (short) -1, true);
        ctx.clientTransaction(1, 0, (short) -2, true);
        ctx.clientFlying(2, true, 0, 64, 0, true, -50F, 0F, true);
        ctx.serverTransaction(3, 0, (short) -3, false);
        ctx.serverPlayerPosLook(3, 0, 64.42, 0, 0F, 0F, PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
        ctx.clientTransaction(4, 0, (short) -3, true);
        ctx.clientAttack(5, 7);
        ctx.clientFlying(5, true, 0, 64.42, 0, true, -90F, 0F, false);
        assertEquals(1.7D, distance[0], 1.0e-3D);
    }

    /** A tick without a look has the one the last tick reported: the hand moved back what the teleport turned. */
    @Test
    void aTickWithoutALookAfterATeleportThatTurned() {
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, 30F, 10F, true);
        ctx.serverPlayerPosLook(2, 3, 65, 3, 30.5F, 10F, 0);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientFlying(3, true, 3, 65, 3, true, 30.5F, 10F, false);
        assertEquals(30.5F, ctx.self().yaw());
        ctx.clientTransaction(4, 0, (short) -1, true);
        ctx.clientFlying(5, true, 3, 65, 3.1, false, 0F, 0F, false);
        assertEquals(30F, ctx.self().yaw());
        assertEquals(10F, ctx.self().pitch());
    }

    /**
     * Two teleports to one place: the client answers the first, its next tick reports that place and look, and it is
     * taken for the second answer, which is still on its way. The ticks after it leave out the look they have reported.
     */
    @Test
    void aTickBetweenTwoTeleportsReportedTheirLook() {
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, 135F, 10F, true);
        for (int i = 0; i < 2; i++) {
            ctx.serverPlayerPosLook(2 + i, 3, 65, 3, -90F, 0F, 0);
            ctx.serverTransaction(2 + i, 0, (short) (-1 - i), false);
        }
        ctx.clientFlying(5, true, 3, 65, 3, true, -90F, 0F, false); // the answer to the first
        ctx.clientTransaction(5, 0, (short) -1, true);
        ctx.clientFlying(6, true, 3, 65, 3, true, -90F, 0F, false); // a tick
        ctx.clientFlying(7, true, 3, 64.902, 3, false, 0F, 0F, false);
        assertEquals(-90F, ctx.self().yaw());
        ctx.clientFlying(8, true, 3, 65, 3, true, -90F, 0F, false); // the answer to the second
        ctx.clientTransaction(8, 0, (short) -2, true);
        ctx.clientFlying(9, true, 3.1, 65, 3, false, 0F, 0F, true);
        assertEquals(-90F, ctx.self().yaw());
        assertEquals(0F, ctx.self().pitch());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void teleportAnsweredBeforeLaterTransactionAck() {
        ctx.serverTransaction(0, 0, (short) -10, false);
        ctx.clientTransaction(1, 0, (short) -10, true);
        ctx.serverPlayerPosLook(2, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(2, 0, (short) -11, false);
        ctx.clientFlying(3, true, 3, 65, 3, true, 0F, 0F, false);
        ctx.clientTransaction(4, 0, (short) -11, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void missingTeleportAnswerIsDroppedOnceLaterTransactionIsAcked() {
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientFlying(1, true, 9, 65, 9, true, 0F, 0F, true); // not the answer
        ctx.clientTransaction(2, 0, (short) -1, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(1, ctx.unansweredTeleports());
    }

    @Test
    void repeatedTeleportsOverManyTransactionsAreAnsweredWithoutTicks() {
        // Spigot repeats a teleport for every late packet; at 300 ms ping 50 were on the way before the first answer.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        for (int i = 0; i < 50; i++) {
            ctx.serverPlayerPosLook(i, 3, 65, 3, 0F, 0F, 0);
            ctx.serverTransaction(i, 0, (short) (-1 - i), false);
        }
        for (int i = 0; i < 50; i++) {
            ctx.clientFlying(100 + i, true, 3, 65, 3, true, 0F, 0F, false);
            ctx.clientTransaction(100 + i, 0, (short) (-1 - i), true);
        }
        assertEquals(0, ticks.size());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(50, ctx.teleportAnswers());
        ctx.clientFlying(200, true, 3, 65, 3, true, 0F, 0F, false);
        assertEquals(1, ticks.size());
    }

    @Test
    void burstOfIdenticalTeleportsIsAnsweredWithoutTicks() {
        // A player stuck in a block: a plugin sends dozens of setbacks at once, more than the queue holds.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        for (int i = 0; i < 40; i++) {
            ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, 0);
        }
        ctx.serverTransaction(0, 0, (short) -1, false);
        for (int i = 0; i < 40; i++) {
            ctx.clientFlying(1, true, 3, 65, 3, true, 0F, 0F, false);
        }
        ctx.clientTransaction(2, 0, (short) -1, true);
        assertEquals(0, ticks.size());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    /**
     * From a recording (2026-11-29): two setbacks to the join position with a transaction between,
     * the client lagging. It answers the first, sends its next tick (no movement: the S08 zeroed the motion) at the
     * same place in the same rotation (taken as the second answer: nothing tells them apart yet), walks 45 ticks and
     * only then answers the second, before the transaction after it: that late C06 is an answer, not a tick.
     */
    @Test
    void lateAnswerToASecondTeleportThereIsNotATick() {
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65, 3, 10F, 5F, 0);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.serverPlayerPosLook(2, 3, 65, 3, 10F, 5F, 0);
        ctx.serverTransaction(2, 0, (short) -3, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientFlying(4, true, 3, 65, 3, true, 10F, 5F, false); // answer to the first
        ctx.clientTransaction(5, 0, (short) -2, true);
        ctx.clientFlying(6, true, 3, 65, 3, true, 10F, 5F, false); // the next tick, not moved
        for (int i = 1; i <= 5; i++) {
            ctx.clientFlying(6 + i, true, 3 + 0.2 * i, 65, 3, false, 0F, 0F, true);
        }
        ctx.clientFlying(20, true, 3, 65, 3, true, 10F, 5F, false); // answer to the second
        ctx.clientTransaction(21, 0, (short) -3, true);
        assertEquals(3, ctx.teleportAnswers());
        assertEquals(5, ticks.size());
        assertEquals(3.0, ctx.teleportAnswerX(), 0.0);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    /**
     * Join with a spawn plugin (BadPacketsM at join, 2026-12-19): the plugin teleports in PlayerJoinEvent, then
     * PlayerList writes the join S08 to the same place in the same rotation, the same server tick (no transaction
     * between) but after the chunk map work. The client answered the first, fell in its unloaded chunk (0.098 a tick,
     * 1.8.9 ticks while the terrain downloads) and answers the second: its answer, not a late one to the first.
     */
    @Test
    void joinTeleportAfterASpawnPluginTeleportToTheSamePlaceIsAnswered() {
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.clientFlying(0, true, 8.5, 64.31399998664854, 8.5, false, 0F, 0F, false); // world spawn, terrain loading
        ctx.serverPlayerPosLook(1, 261.5, 64, -123.5, 290.4F, 3.7F, 0); // the plugin's teleport
        ctx.clientFlying(2, true, 261.5, 64, -123.5, true, 290.4F, 3.7F, false); // its answer
        ctx.clientFlying(3, true, 261.5, 64, -123.5, true, 290.4F, 3.7F, false); // next tick (motion zeroed)
        ctx.clientFlying(4, true, 261.5, 63.90199999809265, -123.5, false, 0F, 0F, false); // falls
        ctx.serverPlayerPosLook(5, 261.5, 64, -123.5, 290.4F, 3.7F, 0); // the join S08
        ctx.clientFlying(6, true, 261.5, 64, -123.5, true, 290.4F, 3.7F, false); // its answer
        ctx.serverTransaction(7, 0, (short) -1, false); // the first transaction, next tick
        ctx.clientFlying(8, true, 261.5, 64, -123.5, false, 0F, 0F, false); // next tick: C04, rotation unchanged
        ctx.clientTransaction(9, 0, (short) -1, true);
        assertEquals(2, ctx.teleportAnswers());
        assertEquals(4, ticks.size());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    /**
     * Live test of #370, 1.16.5 at 200 ms: Spigot writes two S08s at join, the first before the session exists. The
     * client answered it, fell in its unloaded chunk (each fall was refused by an S08) and only then answered the
     * second, so every answer after it was taken one teleport early. The last one, between two ticks that stood still,
     * was judged as a tick: its onGround false made the client's next status packet one "that changes nothing" (TimerA).
     */
    @Test
    void answersShiftedByAnUnseenJoinTeleportAreNoTicks() {
        for (int protocol : new int[]{47, 754}) {
            PlayerContext c = new PlayerContext(UUID.randomUUID(), "t");
            List<Long> ticks = new ArrayList<>();
            c.clientVersion(0, protocol);
            c.addTickListener((p, nanos) -> ticks.add(nanos));
            c.serverPlayerPosLook(0, 3, 4, 3, 135F, 10F, 0); // the second join S08
            c.clientFlying(1, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the first
            c.clientFlying(2, true, 3, 4, 3, true, 135F, 10F, false); // its next tick
            c.clientFlying(3, true, 3, 3.921599998474121, 3, false, 0F, 0F, false); // falls
            c.serverPlayerPosLook(4, 3, 4, 3, 135F, 10F, 0);
            c.serverTransaction(5, 0, (short) -1, false);
            c.serverPlayerPosLook(6, 3, 4, 3, 135F, 10F, 0);
            c.serverTransaction(7, 0, (short) -2, false);
            c.clientFlying(8, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the second join S08
            c.clientFlying(9, true, 3, 4, 3, false, 0F, 0F, false); // its next tick
            c.clientFlying(10, false, 0, 0, 0, false, 0F, 0F, true); // lands
            int before = ticks.size();
            c.clientFlying(11, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the first refused fall
            assertEquals(before, ticks.size(), "protocol " + protocol);
            assertEquals(true, c.self().tickGround(), "protocol " + protocol);
            c.clientTransaction(12, 0, (short) -1, true);
            c.clientFlying(13, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the second
            c.clientTransaction(14, 0, (short) -2, true);
            assertEquals(before, ticks.size(), "protocol " + protocol);
            assertEquals(0, c.pendingTeleports());
            assertEquals(0, c.unansweredTeleports());
        }
    }

    /** The same with three refused falls in one server tick (1.20.1): the extra answer comes right after another one. */
    @Test
    void answerAfterAnswersShiftedByAnUnseenJoinTeleportIsNoTick() {
        for (int protocol : new int[]{47, 763}) {
            PlayerContext c = new PlayerContext(UUID.randomUUID(), "t");
            List<Long> ticks = new ArrayList<>();
            c.clientVersion(0, protocol);
            c.addTickListener((p, nanos) -> ticks.add(nanos));
            c.serverPlayerPosLook(0, 3, 4, 3, 135F, 10F, 0); // the second join S08
            c.clientFlying(1, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the first
            c.clientFlying(2, true, 3, 4, 3, true, 135F, 10F, false); // its next tick
            c.clientFlying(3, true, 3, 3.921599998474121, 3, false, 0F, 0F, false); // falls
            for (int i = 0; i < 3; i++) {
                c.serverPlayerPosLook(4, 3, 4, 3, 135F, 10F, 0);
            }
            c.serverTransaction(5, 0, (short) -1, false);
            c.clientFlying(8, true, 3, 4, 3, true, 135F, 10F, false); // the answer to the second join S08
            c.clientFlying(9, true, 3, 4, 3, false, 0F, 0F, false); // its next tick
            c.clientFlying(10, false, 0, 0, 0, false, 0F, 0F, true); // lands
            int before = ticks.size();
            for (int i = 0; i < 3; i++) {
                c.clientFlying(11 + i, true, 3, 4, 3, true, 135F, 10F, false); // the answers to the three
            }
            assertEquals(before, ticks.size(), "protocol " + protocol);
            assertEquals(true, c.self().tickGround(), "protocol " + protocol);
            c.clientTransaction(14, 0, (short) -1, true);
            assertEquals(0, c.pendingTeleports());
            assertEquals(0, c.unansweredTeleports());
        }
    }

    /** A C06 in the earlier teleport's rotation is its late answer even when a teleport to the same place waits. */
    @Test
    void lateAnswerInTheEarlierRotationIsNotTheNextTeleportsAnswer() {
        ctx.serverPlayerPosLook(1, 3, 65, 3, 10F, 5F, 0);
        ctx.clientFlying(2, true, 3, 65, 3, true, 10F, 5F, false); // taken as the first answer (a tick, really)
        ctx.clientFlying(3, true, 3.2, 65, 3, false, 0F, 0F, true);
        ctx.serverPlayerPosLook(4, 3, 65, 3, 80F, 5F, 0);
        ctx.clientFlying(5, true, 3, 65, 3, true, 10F, 5F, false); // the first one's real answer, late
        assertEquals(1, ctx.pendingTeleports());
        ctx.clientFlying(6, true, 3, 65, 3, true, 80F, 5F, false); // the second's answer
        ctx.serverTransaction(7, 0, (short) -1, false);
        ctx.clientTransaction(8, 0, (short) -1, true);
        assertEquals(3, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    /**
     * 1.7.10 through ViaRewind: the C06 echoes the S08's onGround (ViaRewind writes the client's last one) and its raw
     * rotation, and its feet y went through {@code y + 1.62F - 1.62F}.
     */
    @Test
    void legacyClientAnswerOnGroundWithRawRotationAndRoundedYIsMatched() {
        List<float[]> answers = new ArrayList<>();
        ctx.addListeners((PlayerContext.TeleportAnswerListener)
                (p, nanos, judged, matched, yaw, pitch, expectedYaw, expectedPitch, flags) ->
                answers.add(new float[]{matched ? 1 : 0, yaw}));
        ctx.clientVersion(0, 5);
        double y = 63.04433091461737;
        double answerY = y + (double) 1.62F - (double) 1.62F;
        assertEquals(false, answerY == y, "a y the round trip changes");
        ctx.clientFlying(1, true, 3, y, 3, false, 0F, 0F, true); // standing
        ctx.serverPlayerPosLook(2, 9.5, y, 9.5, 400F, 10F, 0);
        ctx.clientFlying(3, true, 9.5, answerY, 9.5, true, 400F, 10F, true);
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientTransaction(5, 0, (short) -1, true);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(1, answers.size());
        assertEquals(1F, answers.get(0)[0], "1.7.10 sends the S08's yaw, not yaw % 360");
    }

    /** A 1.8.9 C06 on the ground at the teleport position is a tick, not the answer (that one says onGround false). */
    @Test
    void groundedC06IsNotA189Answer() {
        ctx.serverPlayerPosLook(1, 9.5, 64, 9.5, 0F, 0F, 0);
        ctx.clientFlying(2, true, 9.5, 64, 9.5, true, 0F, 0F, true);
        assertEquals(1, ctx.pendingTeleports());
        ctx.serverTransaction(3, 0, (short) -1, false);
        ctx.clientTransaction(4, 0, (short) -1, true);
        assertEquals(1, ctx.unansweredTeleports());
    }

    /**
     * {@code /tp ~ ~1 ~}: the client adds the relative axes to its own position and answers from there, before its next
     * tick. Before 2026-12-22 such an S08 was not followed: its answer counted as a tick (TimerA, PredictionA).
     */
    @Test
    void relativeTeleportIsAnsweredFromTheClientsOwnPosition() {
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientTransaction(1, 0, (short) -1, true);
        ctx.clientFlying(2, true, 3.25, 65, 3, false, 0F, 0F, true);
        ctx.serverPlayerPosLook(3, 0, 1, 9, 0F, 0F, 0x03); // x and y relative, z absolute
        ctx.serverTransaction(3, 0, (short) -2, false);
        ctx.clientFlying(4, true, 3.5, 65, 3, false, 0F, 0F, true); // a tick before it got there
        assertEquals(1, ctx.pendingTeleports());
        ctx.clientFlying(5, true, 3.5, 66, 9, true, 0F, 0F, false);
        assertEquals(0x03, ctx.teleportAnswerKeeps());
        ctx.clientTransaction(5, 0, (short) -2, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(2, ticks.size());
        assertEquals(66.0, ctx.teleportAnswerY(), 0.0);
        ctx.clientFlying(6, true, 3.75, 66, 9, false, 0F, 0F, false);
        assertEquals(PlayerContext.RELATIVE_POSITION, ctx.teleportAnswerKeeps(), "starts over with the next tick");
    }

    /** From a position the client left out, a relative answer is within 0.03 of the last reported one plus the offset. */
    @Test
    void relativeTeleportFromALeftOutPosition() {
        ctx.clientFlying(1, true, 3, 65, 3, false, 0F, 0F, true);
        ctx.clientFlying(2, false, 0, 0, 0, false, 0F, 0F, true);
        ctx.serverPlayerPosLook(3, 0, 1, 0, 0F, 0F, 0x07);
        ctx.clientFlying(4, true, 3.05, 66, 3, true, 0F, 0F, false); // too far: a tick
        assertEquals(1, ctx.pendingTeleports());
        ctx.clientFlying(5, false, 0, 0, 0, false, 0F, 0F, true);
        ctx.clientFlying(6, true, 3.07, 67.02, 3.02, true, 0F, 0F, false); // 0.0346 in all: a tick too
        assertEquals(1, ctx.pendingTeleports());
        ctx.serverPlayerPosLook(5, 0, 1, 0, 0F, 0F, 0x07);
        ctx.clientFlying(6, false, 0, 0, 0, false, 0F, 0F, true);
        ctx.clientFlying(7, true, 3.09, 68.02, 3.02, true, 0F, 0F, false);
        assertEquals(1, ctx.teleportAnswers());
    }

    /** What the velocities around a teleport leave: cleared before an absolute axis, not yet there after a pending one. */
    @Test
    void velocitiesAreCountedAroundATeleport() {
        ctx.serverJoinGame(0, 1);
        ctx.clientFlying(1, true, 3, 65, 3, false, 0F, 0F, true);
        ctx.serverEntityVelocity(2, 1, 100, 100, 100);
        ctx.serverPlayerPosLook(2, 3, 0, 3, 0F, 0F, 0x02);
        ctx.serverExplosion(2, 1F, 1F, 1F);
        assertEquals(2, ctx.serverMotions());
        assertEquals(1, ctx.pendingTeleportMotions());
        ctx.clientFlying(3, true, 3, 65, 3, true, 0F, 0F, false);
        assertEquals(Long.MAX_VALUE, ctx.pendingTeleportMotions());
        assertEquals(1, ctx.teleportAnswerMotions());
        assertEquals(1, ctx.teleportClearedX());
        assertEquals(0, ctx.teleportClearedY());
        assertEquals(1, ctx.teleportClearedZ());
    }

    /** A rider answers a relative teleport from its seat, which it does not send: given up, not counted as ignored. */
    @Test
    void unmatchedRelativeTeleportIsNotCountedAsIgnored() {
        ctx.clientFlying(1, true, 3, 65, 3, false, 0F, 0F, true);
        ctx.serverPlayerPosLook(2, 0, 1, 0, 0F, 0F, 0x07);
        ctx.serverTransaction(3, 0, (short) -1, false);
        ctx.clientTransaction(4, 0, (short) -1, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(1, ctx.lostTeleports());
        assertEquals(0, ctx.unansweredTeleports());
    }

    // ---- setback state machine (#78): a setback is an S08 like any other, matched in write order ----

    /** A setback, then the server's own teleport (/tp, pearl) before the client answered: both answered in order. */
    @Test
    void serverTeleportBetweenASetbackAndItsAnswer() {
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65, 3, 0F, 0F, 0); // setback
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.serverPlayerPosLook(2, 40, 70, 40, 0F, 0F, 0); // /tp
        ctx.serverTransaction(2, 0, (short) -3, false);
        // Held-back ticks the client sent before it processed anything: moves, not answers.
        ctx.clientFlying(3, true, 9, 65, 9, false, 0F, 0F, true);
        ctx.clientFlying(4, true, 9.3, 65, 9, false, 0F, 0F, true);
        assertEquals(2, ctx.pendingTeleports());
        ctx.clientTransaction(5, 0, (short) -1, true);
        ctx.clientFlying(6, true, 3, 65, 3, true, 0F, 0F, false); // setback answer
        ctx.clientTransaction(7, 0, (short) -2, true);
        ctx.clientFlying(8, true, 40, 70, 40, true, 0F, 0F, false); // /tp answer
        ctx.clientTransaction(9, 0, (short) -3, true);
        ctx.clientFlying(10, true, 40.1, 70, 40, false, 0F, 0F, true);
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(2, ctx.teleportAnswers());
        assertEquals(40.0, ctx.teleportAnswerX(), 0.0);
        assertEquals(3, ticks.size());
    }

    /** Only the newer of two setbacks answered (an AntiSetback that skips one): neither counts as answered. */
    @Test
    void answerToTheNewerTeleportOnlyIsNotAnAnswer() {
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.serverPlayerPosLook(2, 5, 65, 5, 0F, 0F, 0);
        ctx.serverTransaction(2, 0, (short) -3, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientFlying(4, true, 5, 65, 5, true, 0F, 0F, false); // the second's position, first still pending
        ctx.clientTransaction(5, 0, (short) -2, true);
        ctx.clientTransaction(6, 0, (short) -3, true);
        assertEquals(0, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(2, ctx.unansweredTeleports());
    }

    /** A setback the client never answered, then the next one to the same place: that one is answered. */
    @Test
    void lostAnswerThenANewSetback() {
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.clientTransaction(2, 0, (short) -1, true);
        ctx.clientFlying(3, true, 9, 65, 9, true, 0F, 0F, true); // no answer
        ctx.clientTransaction(4, 0, (short) -2, true);
        assertEquals(1, ctx.unansweredTeleports());
        assertEquals(0, ctx.pendingTeleports());
        ctx.serverPlayerPosLook(5, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(5, 0, (short) -3, false);
        ctx.clientFlying(6, true, 3, 65, 3, true, 0F, 0F, false);
        ctx.clientTransaction(7, 0, (short) -3, true);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
        assertEquals(1, ctx.unansweredTeleports());
    }

    /** A C06 at the setback position before the client processed the transaction ahead of it is not the answer. */
    @Test
    void answerShapedMoveBeforeTheTransactionAheadIsNotTheAnswer() {
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.clientFlying(2, true, 3, 65, 3, true, 0F, 0F, false); // forged early, the S08 cannot be processed yet
        assertEquals(0, ctx.teleportAnswers());
        assertEquals(1, ctx.pendingTeleports());
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientFlying(4, true, 3, 65, 3, true, 0F, 0F, false);
        ctx.clientTransaction(5, 0, (short) -2, true);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.pendingTeleports());
    }

    @Test
    void thirtyPlacesInFlightAreAllAnswered() {
        // A server that catches up after a hang writes one setback a tick, all before the first answer.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        for (int i = 0; i < 30; i++) {
            ctx.serverTransaction(0, 0, (short) (-1 - i), false);
            ctx.serverPlayerPosLook(0, i, 65, 3, 0F, 0F, 0);
        }
        for (int i = 0; i < 30; i++) {
            ctx.clientTransaction(1, 0, (short) (-1 - i), true);
            ctx.clientFlying(1, true, i, 65, 3, true, 0F, 0F, false);
        }
        assertEquals(30, ctx.teleportAnswers());
        assertEquals(0, ticks.size());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void aPacketAfterAnActionWhereTheClientStandsIsItsTick() {
        // Set back in place while digging: the tick after one answer looks like the next one, but an answer goes out
        // before the frame's ticks, so what comes after an action of the tick is the tick's own packet.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, 0);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, 0);
        ctx.clientTransaction(1, 0, (short) -1, true);
        ctx.clientFlying(1, true, 3, 65, 3, true, 0F, 0F, false);
        ctx.clientDigging(2, ConnectionEvents.DIG_START);
        ctx.clientFlying(2, true, 3, 65, 3, true, 0F, 0F, false);
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(1, ticks.size());
        ctx.clientFlying(3, true, 3, 65, 3, true, 0F, 0F, false);
        assertEquals(2, ctx.teleportAnswers());
        assertEquals(1, ticks.size());
    }

    @Test
    void aJumpThroughTheTeleportsPlaceIsNotItsAnswer() {
        // Jumping on the spot and set back to where it was some ticks ago: the next jump passes that height while the
        // S08 is on its way.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.clientFlying(0, true, 3, 65, 3, true, 40F, 10F, true);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65.42, 3, 0F, 0F, 0);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.clientTransaction(2, 0, (short) -1, true);
        ctx.clientFlying(3, true, 3, 65.42, 3, true, 41F, 10F, false);
        assertEquals(2, ticks.size());
        assertEquals(0, ctx.teleportAnswers());
        ctx.clientFlying(4, true, 3, 65.75, 3, true, 42F, 10F, false);
        ctx.clientFlying(5, true, 3, 65.42, 3, true, 0F, 0F, false);
        ctx.clientTransaction(5, 0, (short) -2, true);
        assertEquals(3, ticks.size());
        assertEquals(1, ctx.teleportAnswers());
        assertEquals(0, ctx.unansweredTeleports());
    }

    @Test
    void aJumpThroughThePlaceBehindAnActionIsNotTheAnswerInItsRotation() {
        // As above with a setback that leaves the rotation alone: the action before the packet shows that it is a
        // tick's (packet fuzzer, teleports, seed 7001079).
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        int relative = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
        ctx.clientFlying(0, true, 3, 65.42, 3, true, 40F, 10F, false);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 3, 65.7532, 3, 0F, 0F, relative);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.clientTransaction(2, 0, (short) -1, true);
        ctx.clientSwing(3);
        ctx.clientFlying(3, true, 3, 65.7532, 3, true, 41F, 10F, false);
        assertEquals(2, ticks.size());
        assertEquals(0, ctx.teleportAnswers());
        ctx.clientFlying(4, true, 3, 65.7532, 3, true, 41F, 10F, false);
        assertEquals(2, ticks.size());
        assertEquals(1, ctx.teleportAnswers());
        ctx.clientTransaction(5, 0, (short) -2, true);
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(1, ctx.teleportAnswers());
    }

    @Test
    void theAnswerToASetbackThatKeepsTheRotationMayComeAfterATickAtItsPlace() {
        // Two S08s to one place, the second leaves the rotation alone. The tick after the first answer looks like the
        // second one; the real one comes some ticks later, in the rotation the client has by then.
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        int relative = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, 0);
        ctx.serverTransaction(0, 0, (short) -2, false);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, relative);
        ctx.serverTransaction(0, 0, (short) -3, false);
        ctx.clientTransaction(1, 0, (short) -1, true);
        ctx.clientFlying(1, true, 3, 65, 3, true, 0F, 0F, false);
        ctx.clientTransaction(1, 0, (short) -2, true);
        ctx.clientFlying(1, true, 3, 65, 3, true, 4F, 7F, false);
        ctx.clientFlying(2, true, 3, 64.9216, 3, true, 6F, 19F, false);
        ctx.clientFlying(3, true, 3, 65, 3, true, 6F, 19F, false);
        assertEquals(3, ctx.teleportAnswers());
        assertEquals(1, ticks.size());
        ctx.clientTransaction(3, 0, (short) -3, true);
        assertEquals(0, ctx.unansweredTeleports());
        // Not again: the next such packet is a tick.
        ctx.clientFlying(4, true, 3, 65, 3, true, 6F, 19F, false);
        assertEquals(2, ticks.size());
    }

    @Test
    void aTickAtTheAnsweredPlaceMayHaveBeenTheAnswer() {
        // As above, but the second answer comes before the client has moved away: it looks like the tick after the
        // packet taken for it.
        List<Boolean> maybe = new ArrayList<>();
        List<Integer> doubt = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> {
            maybe.add(p.maybeTeleportAnswer());
            doubt.add(p.teleportAnswerDoubt());
        });
        int relative = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, relative);
        ctx.serverTransaction(0, 0, (short) -2, false);
        ctx.serverPlayerPosLook(0, 3, 65, 3, 0F, 0F, relative);
        ctx.serverTransaction(0, 0, (short) -3, false);
        ctx.clientTransaction(1, 0, (short) -1, true);
        ctx.clientFlying(1, true, 3, 65, 3, true, 4F, 7F, false);
        ctx.clientTransaction(1, 0, (short) -2, true);
        ctx.clientFlying(1, true, 3, 65, 3, true, 5F, 8F, false);
        assertEquals(2, ctx.teleportAnswers());
        ctx.clientFlying(2, true, 3, 65, 3, true, 5F, 8F, false);
        assertEquals(Arrays.asList(true), maybe);
        assertEquals(Arrays.asList(ClientTick.ANSWER_OR_NEXT_TICK), doubt);
        ctx.clientTransaction(2, 0, (short) -3, true);
        // The transaction after it is answered: no answer comes any more.
        ctx.clientFlying(3, true, 3, 65, 3, true, 5F, 8F, false);
        assertEquals(Arrays.asList(true, false), maybe);
        assertEquals(0, ctx.unansweredTeleports());
    }

    /**
     * {@code /tp ~ ~ ~} right after the join: the first tick there does not move either, and is taken for the answer.
     * The real one comes from where the client is by then, in the rotation it sent last, as no tick does.
     */
    @Test
    void theAnswerToATeleportThatMovesNobodyMayComeATickLater() {
        List<Long> ticks = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> ticks.add(nanos));
        ctx.serverPlayerPosLook(0, 0.5, 67, 0.5, 0F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 67, 0.5, true, 0F, 0F, false);
        assertEquals(1, ctx.teleportAnswers());
        ctx.serverPlayerPosLook(2, 0, 0, 0, 0F, 0F, PlayerContext.RELATIVE_POSITION | PlayerContext.RELATIVE_YAW
                | PlayerContext.RELATIVE_PITCH);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientFlying(3, true, 0.5, 67, 0.5, true, 0F, 0F, false);
        assertEquals(2, ctx.teleportAnswers(), "the first tick, which looks like the answer");
        ctx.clientFlying(4, true, 0.5, 66.9216, 0.5, true, 3F, 0F, false);
        assertEquals(1, ticks.size());
        ctx.clientFlying(5, true, 0.5, 66.9216, 0.5, true, 3F, 0F, false);
        assertEquals(3, ctx.teleportAnswers());
        assertEquals(1, ticks.size());
        assertEquals(PlayerContext.RELATIVE_POSITION, ctx.teleportAnswerKeeps());
        ctx.clientTransaction(6, 0, (short) -1, true);
        ctx.clientFlying(7, true, 0.5, 66.9216, 0.5, true, 3F, 0F, false);
        assertEquals(2, ticks.size(), "no answer is open any more");
    }

    /**
     * Two relative teleports, the second one to where the first put the client: its tick between them reported that place
     * too and is taken for the second answer. Once the real one comes, a position the client leaves out is one near there,
     * and the next relative teleport is answered from there.
     */
    @Test
    void theTickBesideALateAnswerReportedItsPlace() {
        int all = PlayerContext.RELATIVE_POSITION | PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
        ctx.clientFlying(0, true, -0.5, 63, 0.5, true, 0F, 0F, true);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.serverPlayerPosLook(1, 1, 0, 0, 0F, 0F, all);
        ctx.serverTransaction(1, 0, (short) -2, false);
        ctx.serverPlayerPosLook(1, 0, 0, 0, 0F, 0F, all);
        ctx.clientTransaction(2, 0, (short) -1, true);
        ctx.clientFlying(2, true, 0.5, 63, 0.5, true, 0F, 0F, false);
        ctx.clientTransaction(2, 0, (short) -2, true);
        ctx.clientFlying(3, true, 0.5, 63, 0.5, true, 3F, 0F, false);
        assertEquals(2, ctx.teleportAnswers(), "the tick, which looks like the answer");
        ctx.clientFlying(4, true, 0.5, 63, 0.5, true, 3F, 0F, false);
        assertEquals(3, ctx.teleportAnswers());
        ctx.clientFlying(5, false, 0, 0, 0, true, 4F, 0F, true);
        assertEquals(0.5, ctx.self().baseX());
        ctx.serverTransaction(6, 0, (short) -3, false);
        ctx.serverPlayerPosLook(6, 1, 0, 1, 0F, 0F, all);
        ctx.clientTransaction(7, 0, (short) -3, true);
        ctx.clientFlying(7, true, 1.5, 63, 1.5, true, 4F, 0F, false);
        assertEquals(4, ctx.teleportAnswers());
    }
}
