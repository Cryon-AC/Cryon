package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The packet rules on a modern server, whose packets are the client's own and whose clients do more than 1.8's. */
class ModernServerRulesTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;

    private PlayerContext player;
    private BadPacketsChecks checks;
    private long ms;
    private short ping;

    private void join(int client, int server) {
        player = new PlayerContext(UUID.randomUUID(), "test");
        checks = new BadPacketsChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        player.serverVersion(0L, server);
        player.clientVersion(0L, client);
        if (Protocols.sendsTickEnd(client)) {
            player.clientTickEnd(0L);
        }
        player.serverJoinGame(0L, SELF);
        player.serverGameMode(0L, 0);
        ms = 0L;
        ping = -1;
        tick(0F);
        tick(1F);
    }

    /** A tick that moves and turns, on a line of 30 ms. */
    private void tick(float yaw) {
        ms += 50L;
        player.serverTransaction((ms - 30L) * MS, 0, ping, false);
        player.clientTransaction(ms * MS, 0, ping--, true);
        player.clientFlying(ms * MS, true, 1D + ms * 0.001D, 70D, 1D, true, yaw, 0F, true);
    }

    private long failures(CheckType type) {
        return checks.failures(type);
    }

    private void release() {
        player.clientRawFields(ms * MS, ConnectionEvents.RAW_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0, 0, 0);
        player.clientDigging(ms * MS, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }

    private void use() {
        player.clientBlockPlace(ms * MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    // ---- I: what a release ends --------------------------------------------------------------------------------------

    @Test
    void aBrushIsInUseFromItsClickOnTheBlockI() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        use();
        release();
        player.clientBlockPlace(ms * MS, 1);
        player.placeTarget(ms * MS, 2, 69, 1, 8, 16, 8);
        release();
        assertEquals(0L, failures(CheckType.BADPACKETS_I));
        release();
        assertEquals(1L, failures(CheckType.BADPACKETS_I));
    }

    /** With an empty main hand the client sends the off hand's use alone. */
    @Test
    void theOffHandStartsAUseI() {
        join(Protocols.V1_20_5, Protocols.V1_20_5);
        use();
        release();
        player.clientOffhand(ms * MS, ConnectionEvents.OFFHAND_USE, 442, ConnectionEvents.USE_NONE, 0, 0, 0, 0);
        release();
        assertEquals(0L, failures(CheckType.BADPACKETS_I));
        release();
        assertEquals(1L, failures(CheckType.BADPACKETS_I));
    }

    // ---- Z: a teleport that never was ----------------------------------------------------------------------------------

    @Test
    void aTeleportIsConfirmedOnceZ() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        for (int id = 1; id <= 5; id++) {
            player.serverTeleport(ms * MS, id, 5D, 70D, 5D, 0D, 0D, 0D, 0F, 0F, 0);
            player.clientTeleportConfirm(ms * MS, id);
            player.clientFlying(ms * MS, true, 5D, 70D, 5D, true, 0F, 0F, false);
            tick(id);
        }
        assertEquals(0L, failures(CheckType.BADPACKETS_Z));
        player.clientTeleportConfirm(ms * MS, 6);
        tick(1F);
        assertEquals(1L, failures(CheckType.BADPACKETS_Z), "in advance");
        player.clientTeleportConfirm(ms * MS, 5);
        tick(2F);
        assertEquals(2L, failures(CheckType.BADPACKETS_Z), "twice");
    }

    // ---- Y: ticks a /tick makes longer -------------------------------------------------------------------------------

    /** Answers every 50 ms for so long, and no movement packet. */
    private void answerOnly(long forMs) {
        for (long end = ms + forMs; ms < end; ) {
            ms += 50L;
            player.serverTransaction((ms - 30L) * MS, 0, ping, false);
            player.clientTransaction(ms * MS, 0, ping--, true);
        }
    }

    @Test
    void aSlowedServerTickIsNoSilenceY() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        player.serverTickRate(ms * MS, 1F, false); // /tick rate 1: the client ticks once a second as well
        answerOnly(950L);
        tick(2F);
        answerOnly(950L);
        assertEquals(0L, failures(CheckType.BADPACKETS_Y));

        join(Protocols.V1_21_11, Protocols.V1_21_11);
        answerOnly(3000L);
        assertTrue(failures(CheckType.BADPACKETS_Y) > 0L);
    }

    // ---- C, D, T and W: the fields of the packets --------------------------------------------------------------------

    @Test
    void whatNoClientWritesFails() {
        for (int release : new int[] {Protocols.V1_20_5, Protocols.V1_21_11, Protocols.V26_4}) {
            join(release, release);
            player.clientHeldItemChange(ms * MS, 9);
            assertEquals(1L, failures(CheckType.BADPACKETS_C), "slot 9");
            player.clientHeldItemChange(ms * MS, 3);
            player.clientHeldItemChange(ms * MS, 3);
            assertEquals(1L, failures(CheckType.BADPACKETS_D), "the same slot again");
            player.clientRawFields(ms * MS, ConnectionEvents.RAW_ENTITY_ACTION, 3, SELF + 5, 0, 0, 0);
            assertEquals(1L, failures(CheckType.BADPACKETS_T), "another player's sprint");
            player.clientRawFields(ms * MS, ConnectionEvents.RAW_DIG, ConnectionEvents.DIG_DROP_ITEM, 4, 70, 4, 1);
            assertEquals(2L, failures(CheckType.BADPACKETS_T), "a drop with a block");
            player.clientRawFields(ms * MS, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
            assertEquals(1L, failures(CheckType.BADPACKETS_W), "spectating in survival");
        }
    }

    /** startDestroyBlock gives up the old block with the new one's side; stopDestroyBlock with DOWN. */
    @Test
    void theSideOfAnAbortedDigT() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        dig(ConnectionEvents.DIG_START, 2, 1);
        dig(ConnectionEvents.DIG_ABORT, 2, 4);
        dig(ConnectionEvents.DIG_START, 3, 4);
        dig(ConnectionEvents.DIG_ABORT, 3, 0);
        tick(2F);
        assertEquals(0L, failures(CheckType.BADPACKETS_T));
        dig(ConnectionEvents.DIG_START, 2, 1);
        dig(ConnectionEvents.DIG_ABORT, 2, 1);
        tick(3F);
        assertEquals(1L, failures(CheckType.BADPACKETS_T));
    }

    private void dig(int action, int x, int side) {
        if (action != ConnectionEvents.DIG_ABORT) {
            player.clientBlockSequence(ms * MS, x);
        }
        player.clientRawFields(ms * MS, ConnectionEvents.RAW_DIG, action, x, 69, 1, side);
        player.clientDigging(ms * MS, action);
        if (action != ConnectionEvents.DIG_ABORT) {
            player.digTarget(ms * MS, x, 69, 1, -1, 0, 0);
        }
    }

    // ---- a client before 1.16.2, whose packets ViaBackwards rewrites ---------------------------------------------------

    @Test
    void anOlderClientIsHeldToItsAnswersAndItsEntities() {
        join(Protocols.V1_16_2 - 1, Protocols.V1_21_11);
        release();
        release();
        player.clientHeldItemChange(ms * MS, 3);
        player.clientHeldItemChange(ms * MS, 3);
        player.clientRawFields(ms * MS, ConnectionEvents.RAW_ENTITY_ACTION, 3, SELF + 5, 0, 0, 0);
        assertEquals(0L, failures(CheckType.BADPACKETS_I) + failures(CheckType.BADPACKETS_D)
                + failures(CheckType.BADPACKETS_T));
        player.serverTransaction(ms * MS, 0, ping, false);
        player.serverTransaction(ms * MS, 0, (short) (ping - 1), false);
        player.clientTransaction((ms + 30L) * MS, 0, (short) (ping - 1), true); // one answer dropped
        assertEquals(1L, failures(CheckType.BADPACKETS_A));
        clickBeforeTheSpawn((ms + 31L) * MS);
        assertEquals(1L, failures(CheckType.BADPACKETS_C));
    }

    @Test
    void anOlderClientsYawNeverWrapsV() {
        join(Protocols.V1_12, Protocols.V1_21_11);
        tick(178F);
        tick(179F);
        tick(179F); // the same look again: not judged for it
        assertEquals(0L, failures(CheckType.BADPACKETS_V) + failures(CheckType.BADPACKETS_D));
        tick(-179F);
        assertEquals(1L, failures(CheckType.BADPACKETS_V));
    }

    /** Its ViaVersion on a proxy answers for it: it may click on what the answers have not reached. */
    @Test
    void whomAProxyAnswersForIsNotHeldToTheAnswers() {
        join(Protocols.V1_16_4, Protocols.V1_21_11);
        checks.answeredFor();
        clickBeforeTheSpawn(ms * MS);
        tick(30F);
        tick(30F); // the same look again: only a client whose packets are followed is judged for it
        assertEquals(0L, failures(CheckType.BADPACKETS_C) + failures(CheckType.BADPACKETS_U)
                + failures(CheckType.BADPACKETS_D));
    }

    @Test
    void aClientOf1165IsJudgedLikeANewerOne() {
        join(Protocols.V1_16_4, Protocols.V1_21_11);
        clickBeforeTheSpawn(ms * MS);
        tick(30F);
        tick(30F);
        assertEquals(1L, failures(CheckType.BADPACKETS_C) + failures(CheckType.BADPACKETS_U));
        assertEquals(1L, failures(CheckType.BADPACKETS_D));
    }

    private void clickBeforeTheSpawn(long nanos) {
        player.clientAttack(nanos, 4711);
        player.serverEntitySpawn(nanos + MS, 4711, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 70D, 1.5D);
    }

    /** After a reload the entities the client has are not known. */
    @Test
    void aSessionThatBeganLateKnowsNoEntities() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        checks.entitiesUnknown();
        clickBeforeTheSpawn(ms * MS);
        assertEquals(0L, failures(CheckType.BADPACKETS_C) + failures(CheckType.BADPACKETS_U));
    }
}
