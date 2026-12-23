package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review 2026-12-20: an S07 cleared the trackers, the own state and the pending attacks when it was written, so attacks
 * the client sent before processing it were never judged. The client keeps its old world and entity until it does.
 */
class RespawnTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final HitValidator validator = new HitValidator(CheckConfig::defaults);
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private long t = 10;
    private short tx = -1;

    RespawnTest() {
        ctx.addAttackListener(new CombatChecks(CheckConfig::defaults, raised::add));
        ctx.addAttackListener(validator);
        ctx.addAttackListener((p, a) -> statuses.add(a.status));
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
    }

    private short serverTx() {
        ctx.serverTransaction(t++, 0, tx, false);
        return tx--;
    }

    /** The target {@code x} blocks east, known to the client. */
    private void spawn(double x) {
        short before = serverTx();
        ctx.serverSpawnPlayer(t++, TARGET, (int) Math.round((0.5 + x) * 32), 64 * 32, 16);
        short after = serverTx();
        ctx.clientTransaction(t++, 0, before, true);
        ctx.clientTransaction(t++, 0, after, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    /** Swing and attack sent by the old player entity before it processed the S07, then its tick. */
    private long attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        long serial = ctx.attackSerial();
        tick();
        return serial;
    }

    private void respawn() {
        serverTx();
        ctx.serverRespawn(t++);
        ctx.serverPlayerPosLook(t++, 100.5, 70, 100.5, 0F, 0F, 0);
    }

    @Test
    void aFarAttackInFlightAcrossARespawnFailsReach() {
        spawn(6.0D);
        respawn();
        long serial = attack();
        assertEquals(AttackResult.Status.OK, statuses.get(statuses.size() - 1));
        assertEquals(HitValidator.REACH, validator.verdictFor(serial));
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.REACH_A), raised.toString());
    }

    @Test
    void aNearAttackInFlightAcrossARespawnIsAllowed() {
        spawn(2.5D);
        respawn();
        long serial = attack();
        assertEquals(AttackResult.Status.OK, statuses.get(statuses.size() - 1));
        assertEquals(HitValidator.ALLOW, validator.verdictFor(serial));
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void entitiesGoOnceTheRespawnIsProcessed() {
        spawn(2.5D);
        respawn();
        short after = serverTx();
        tick();
        assertNotNull(ctx.entities().get(TARGET));
        ctx.clientTransaction(t++, 0, (short) (after + 1), true);
        ctx.clientTransaction(t++, 0, after, true);
        tick();
        assertNull(ctx.entities().get(TARGET));
    }

    @Test
    void ownStateStaysUntilTheAnswerToALaterTeleport() {
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SNEAKING);
        tick();
        assertTrue(ctx.self().sneaking());
        short before = serverTx();
        // A plugin's teleport, then the respawn and its teleport, with no transaction between them.
        ctx.serverPlayerPosLook(t++, 50.5, 64, 50.5, 0F, 0F, 0);
        ctx.serverRespawn(t++);
        ctx.serverPlayerPosLook(t++, 100.5, 70, 100.5, 0F, 0F, 0);
        tick();
        assertTrue(ctx.self().sneaking() && ctx.self().hasPosition());
        ctx.clientTransaction(t++, 0, before, true);
        ctx.clientFlying(t++, true, 50.5, 64, 50.5, true, 0F, 0F, false);
        assertTrue(ctx.self().sneaking(), "the old entity answered the teleport before the S07");
        ctx.clientFlying(t++, true, 100.5, 70, 100.5, true, 0F, 0F, false);
        assertFalse(ctx.self().sneaking(), "the new entity answered the teleport after it");
        assertTrue(ctx.self().hasPosition());
        assertEquals(100.5D, ctx.self().x());
    }

    @Test
    void ownStateStaysUntilALaterTransactionIsAnswered() {
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SNEAKING);
        tick();
        serverTx();
        ctx.serverRespawn(t++);
        short after = serverTx();
        tick();
        assertTrue(ctx.self().sneaking());
        ctx.clientTransaction(t++, 0, (short) (after + 1), true);
        assertTrue(ctx.self().sneaking());
        ctx.clientTransaction(t++, 0, after, true);
        assertFalse(ctx.self().sneaking());
    }

    /** A proxy names the version a while after the join: a client that loads its world until then still loads it. */
    @Test
    void aVersionNamedLateFindsTheClientStillLoading() {
        PlayerContext late = new PlayerContext(UUID.randomUUID(), "t");
        late.serverJoinGame(0, 1);
        for (int i = 0; i < 100; i++) {
            late.clientFlying(1 + i, false, 0, 0, 0, false, 0F, 0F, false);
        }
        assertTrue(late.loadingWorld(), "not known yet whether it loads");
        late.clientVersion(200, Protocols.V1_21_9);
        late.clientTickEnd(200);
        assertTrue(late.loadingWorld(), "for at most 620 ticks");
        late.clientFlying(201, false, 0, 0, 0, false, 0F, 0F, false);
        assertTrue(late.loadingWorld());
        late.clientFlying(202, true, 0.5, 64, 0.5, false, 0F, 0F, false);
        assertFalse(late.loadingWorld(), "the new player's first tick sends its position");
    }

    /** The 60 ticks of 1.21.4-1.21.8 may be over when the version comes. */
    @Test
    void aVersionNamedLateMayFindTheWaitOver() {
        PlayerContext late = new PlayerContext(UUID.randomUUID(), "t");
        late.serverJoinGame(0, 1);
        for (int i = 0; i < 100; i++) {
            late.clientFlying(1 + i, false, 0, 0, 0, false, 0F, 0F, false);
        }
        late.clientVersion(200, Protocols.V1_21_4);
        late.clientTickEnd(200);
        late.clientFlying(201, false, 0, 0, 0, false, 0F, 0F, false);
        assertFalse(late.loadingWorld());
    }
}
