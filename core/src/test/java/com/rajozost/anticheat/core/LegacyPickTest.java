package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.7.10 runs {@code getMouseOver} before it handles the tick's packets (1.8.9 handles them first, at the start of the
 * frame), so a 1.7 client's clicks in a tick aim at the world of the previous tick: before its own teleport, a destroy
 * or a game-mode change that the tick's packets bring. The same packet stream from a 1.8.9 client is judged as before.
 */
class LegacyPickTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult> results = new ArrayList<>();
    private final List<Integer> removedTargets = new ArrayList<>();
    private short nextTx = -1;
    private long now = 1;

    private void start(boolean legacy, double targetX) {
        if (legacy) {
            ctx.clientVersion(0, 5);
        }
        ctx.addAttackListener((p, a) -> {
            AttackResult copy = new AttackResult();
            copy.status = a.status;
            copy.minPointDistance = a.minPointDistance;
            copy.reachLimit = a.reachLimit;
            results.add(copy);
        });
        ctx.addPacketFieldListener(new PlayerContext.PacketFieldListener() {
            @Override
            public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
            }

            @Override
            public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
                removedTargets.add(entityId);
            }
        });
        ctx.serverJoinGame(now++, 1);
        ctx.serverSpawnPlayer(now++, TARGET, (int) Math.round(targetX * 32), 64 * 32, 0);
        sync();
        tick(0);
        sync();
        tick(0);
    }

    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(now++, 0, id, false);
        ctx.clientTransaction(now++, 0, id, true);
    }

    private void tick(double x) {
        ctx.clientFlying(now++, true, x, 64, 0, true, -90F, 0F, true);
    }

    private void attack() {
        ctx.clientSwing(now++);
        ctx.clientAttack(now++, TARGET);
    }

    /** S08 far away, answered at once, then a click in the same tick: aimed before the teleport on 1.7. */
    private void teleportThenAttack() {
        ctx.serverPlayerPosLook(now++, -20, 64, 0, -90F, 0F, 0);
        short id = nextTx--;
        ctx.serverTransaction(now++, 0, id, false);
        ctx.clientFlying(now++, true, -20, 64, 0, true, -90F, 0F, false);
        ctx.clientTransaction(now++, 0, id, true);
        assertEquals(1, ctx.teleportAnswers());
        attack();
    }

    @Test
    void legacyClickInTheTickOfItsTeleportIsNotJudged() {
        start(true, 2.0D);
        teleportThenAttack();
        assertTrue(Double.isNaN(ctx.lastAttackPointExcess()), "no arrival cancel: " + ctx.lastAttackPointExcess());
        tick(-20);
        assertEquals(AttackResult.Status.NO_ATTACKER_STATE, results.get(0).status);

        // The next tick's mouse-over runs after the teleport: judged from the new position.
        attack();
        assertTrue(ctx.lastAttackPointExcess() > 0.0D);
        tick(-20);
        assertEquals(AttackResult.Status.OK, results.get(1).status);
        assertTrue(results.get(1).minPointDistance > 3.0D);
    }

    @Test
    void modernClickAfterItsTeleportIsJudgedFromTheNewPosition() {
        start(false, 2.0D);
        teleportThenAttack();
        assertTrue(ctx.lastAttackPointExcess() > 0.0D);
        tick(-20);
        assertEquals(AttackResult.Status.OK, results.get(0).status);
        assertTrue(results.get(0).minPointDistance > 3.0D);
    }

    @Test
    void legacyClickOnAPlayerDestroyedInTheSameTickIsNotARemovedTarget() {
        start(true, 2.0D);
        ctx.serverDestroyEntities(now++, new int[]{TARGET});
        sync();
        attack();
        assertEquals(0, removedTargets.size());
        tick(0);
        attack();
        assertEquals(1, removedTargets.size());
    }

    @Test
    void modernClickOnAPlayerItsClientDestroyedIsARemovedTarget() {
        start(false, 2.0D);
        ctx.serverDestroyEntities(now++, new int[]{TARGET});
        sync();
        attack();
        assertEquals(1, removedTargets.size());
    }

    @Test
    void legacyClickInTheTickCreativeEndsStillHasCreativeReach() {
        start(true, 5.0D);
        ctx.serverGameMode(now++, GameModeTracker.CREATIVE);
        sync();
        tick(0);
        ctx.serverGameMode(now++, GameModeTracker.SURVIVAL);
        sync();
        attack();
        assertTrue(ctx.lastAttackPointExcess() < 0.0D, "6 blocks at the pick: " + ctx.lastAttackPointExcess());
        tick(0);
        assertEquals(AttackResult.CREATIVE_REACH, results.get(0).reachLimit);

        attack();
        assertTrue(ctx.lastAttackPointExcess() > 0.0D);
        tick(0);
        assertEquals(AttackResult.SURVIVAL_REACH, results.get(1).reachLimit);
    }

    @Test
    void modernClickAfterCreativeEndsHasSurvivalReach() {
        start(false, 5.0D);
        ctx.serverGameMode(now++, GameModeTracker.CREATIVE);
        sync();
        tick(0);
        ctx.serverGameMode(now++, GameModeTracker.SURVIVAL);
        sync();
        attack();
        assertTrue(ctx.lastAttackPointExcess() > 0.0D);
        tick(0);
        assertEquals(AttackResult.SURVIVAL_REACH, results.get(0).reachLimit);
    }
}
