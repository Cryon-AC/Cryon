package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.MobHulls;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mobs spawned while the full model is full are judged by ReachB on the box of their server positions. */
class MobHullsTest {

    private static final int ZOMBIE = 54;
    private static final int MOB = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Integer> verdicts = new ArrayList<>();
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private final List<AttackResult.Status> others = new ArrayList<>();
    private final CheckConfig cfg = CheckConfig.defaults();
    private short nextTx = -1;
    private long time = 10;

    MobHullsTest() {
        ctx.addAttackListener(new AttackListener() {
            @Override
            public void onAttack(PlayerContext player, AttackResult a) {
                statuses.add(a.status);
                verdicts.add(HitValidator.verdict(cfg, a));
            }

            @Override
            public boolean acceptsMobs() {
                return true;
            }
        });
        ctx.addAttackListener((p, a) -> others.add(a.status));
        ctx.serverJoinGame(0, 1);
        ctx.clientFlying(1, true, 0, 64, 0, true, -90F, 0F, true);
        // The full model's mobs, far behind the attacker.
        for (int i = 0; i < PlayerContext.MAX_MOBS; i++) {
            ctx.serverSpawnMob(2, 100 + i, ZOMBIE, -40 * 32, 64 * 32, i * 32);
        }
        sync();
        tick();
    }

    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(time, 0, id, false);
        ctx.clientTransaction(time++, 0, id, true);
    }

    private void tick() {
        ctx.clientFlying(time++, true, 0, 64, 0, true, -90F, 0F, true);
    }

    private void spawn(double blocks) {
        ctx.serverSpawnMob(time++, MOB, ZOMBIE, (int) Math.round(blocks * 32), 64 * 32, 0);
        sync();
        tick();
        sync();
        tick();
    }

    private void attack() {
        ctx.clientSwing(time);
        ctx.clientAttack(time++, MOB);
        ctx.clientFlying(time++, false, 0, 0, 0, true, -90F, 0F, true);
    }

    @Test
    void mobBeyondTheCapIsKeptAsABox() {
        spawn(5.0);
        assertNull(ctx.mobs().get(MOB));
        assertNotNull(ctx.mobHulls().get(MOB));
    }

    @Test
    void hitOnAMobBeyondTheCapAndBeyondReachIsRefused() {
        spawn(5.0);
        attack();
        assertEquals(AttackResult.Status.DEGRADED, statuses.get(0));
        assertEquals(HitValidator.REACH, (int) verdicts.get(0));
        assertEquals(AttackResult.Status.UNKNOWN_TARGET, others.get(0), "listeners that do not judge mobs");
    }

    @Test
    void hitOnAMobBeyondTheCapWithinReachIsAllowed() {
        // 3.3 blocks: the zombie's near face is 3.0 away, minus the border.
        spawn(3.3);
        attack();
        assertEquals(AttackResult.Status.DEGRADED, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void everyPositionItWasSentAtCounts() {
        // Sent next to the attacker, then away: the client may still show it on the way.
        spawn(2.5);
        ctx.serverEntityRelativeMove(time++, MOB, 3 * 32, 0, 0, true);
        attack();
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void hitBeforeTheClientHasTheSpawnIsNotOnTheClient() {
        spawn(5.0);
        ctx.serverDestroyEntities(time++, new int[]{MOB});
        ctx.serverSpawnMob(time++, MOB, ZOMBIE, 5 * 32, 64 * 32, 0);
        attack();
        assertEquals(AttackResult.Status.NOT_ON_CLIENT, statuses.get(0));
    }

    @Test
    void mobGetsTheFullModelOnceThereIsRoom() {
        spawn(5.0);
        ctx.serverDestroyEntities(time++, new int[]{100});
        sync();
        tick();
        assertEquals(PlayerContext.MAX_MOBS - 1, ctx.mobs().size());
        ctx.serverEntityRelativeMove(time++, MOB, 32, 0, 0, true);
        assertNull(ctx.mobHulls().get(MOB));
        assertNotNull(ctx.mobs().get(MOB));
        // Its client position is somewhere in the box it had: judged on it until its updates catch up.
        assertTrue(ctx.mobs().get(MOB).degraded());
        attack();
        assertEquals(HitValidator.REACH, (int) verdicts.get(0));
    }

    @Test
    void removedHullsAreForgottenOnceTheClientHasThemGone() {
        MobHulls hulls = new MobHulls(4);
        for (int i = 0; i < 4; i++) {
            hulls.onSpawn(i, ZOMBIE, 0, 0, 0, 1, 2);
        }
        hulls.onDestroy(0, 5);
        hulls.onDestroy(1, 9);
        // Full: the one the client has certainly removed (acked 6 > 5) makes room, the other stays.
        hulls.onSpawn(10, ZOMBIE, 0, 0, 0, 6, 6);
        assertNull(hulls.get(0));
        assertNotNull(hulls.get(1));
        assertNotNull(hulls.get(10));
        // Full again and nothing removable: the new one is not kept.
        hulls.onSpawn(11, ZOMBIE, 0, 0, 0, 7, 7);
        assertNull(hulls.get(11));
        assertEquals(4, hulls.size());
        assertFalse(hulls.get(1).spawnedOnClient(1));
    }
}
