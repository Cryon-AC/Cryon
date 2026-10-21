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
}
