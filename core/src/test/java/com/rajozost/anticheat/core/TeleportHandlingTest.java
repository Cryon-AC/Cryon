package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
     * Test-mode replay #26 from mc-test (2026-11-29): two setbacks to the join position with a transaction between,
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
}
