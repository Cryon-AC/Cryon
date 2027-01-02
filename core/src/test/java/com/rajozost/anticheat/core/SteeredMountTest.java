package com.rajozost.anticheat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A player on a 1.8 server gets off a horse that the server has 6 blocks away and hits it: a 1.9+ client steered it by
 * itself to somewhere else, and shows it there until it is sent a place.
 */
class SteeredMountTest {

    private static final int SELF = 1;
    private static final int HORSE = 7;

    private final PlayerContext ctx = new PlayerContext(new UUID(0L, 1L), "t");
    private final List<Integer> verdicts = new ArrayList<>();
    private short tx = -1;
    private long now = 10L;

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            ctx.serverTransaction(now++, 0, tx, false);
            ctx.clientTransaction(now++, 0, tx--, true);
            ctx.clientFlying(now++, true, 0.0D, 64.0D, 0.0D, true, -90.0F, 0.0F, true);
        }
    }

    private int hit() {
        verdicts.clear();
        ctx.clientSwing(now++);
        ctx.clientAttack(now++, HORSE);
        ticks(1);
        return verdicts.get(0);
    }

    private void ride(int protocol) {
        ctx.clientVersion(0L, protocol);
        CheckConfig config = CheckConfig.defaults();
        ctx.addAttackListener(new AttackListener() {
            @Override
            public void onAttack(PlayerContext player, AttackResult a) {
                verdicts.add(a.status == AttackResult.Status.OK ? HitValidator.verdict(config, a) : -2);
            }

            @Override
            public boolean acceptsMobs() {
                return true;
            }
        });
        ctx.serverJoinGame(0L, SELF);
        ctx.serverSpawnMob(now++, HORSE, 100, 6 * 32, 64 * 32, 0);
        ctx.serverEntityRotation(now++, HORSE, true);
        ticks(5);
        ctx.serverAttachEntity(now++, SELF, HORSE);
        ticks(5);
        ctx.serverAttachEntity(now++, SELF, -1);
        ticks(3);
    }

    @Test
    void isHitWhereTheClientLeftIt() {
        for (int protocol : new int[] {Protocols.V1_9, Protocols.V1_21_11}) {
            SteeredMountTest t = new SteeredMountTest();
            t.ride(protocol);
            assertNotEquals(HitValidator.REACH, t.hit(), "" + protocol);
        }
    }

    @Test
    void isWhereTheServerHasItOnceTheClientWasSentThat() {
        for (int protocol : new int[] {Protocols.V1_9, Protocols.V1_21_11}) {
            SteeredMountTest t = new SteeredMountTest();
            t.ride(protocol);
            t.ctx.serverEntityRelativeMove(t.now++, HORSE, 0, 0, 0, true);
            t.ticks(40);
            assertEquals(HitValidator.REACH, t.hit(), "" + protocol);
        }
    }

    @Test
    void staysThereOnAnOlderClient() {
        SteeredMountTest t = new SteeredMountTest();
        t.ride(Protocols.V1_8);
        assertEquals(HitValidator.REACH, t.hit());
    }
}
