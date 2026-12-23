package com.rajozost.anticheat.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The packet-order facts {@link PlayerContext} records for the KillAura checks. */
class PacketOrderFactsTest {

    private static final int FRONT = 7;

    private static final class Facts {
        boolean swung;
        boolean afterEntityAction;
        boolean ackedAfterArrival;
        boolean answeredAfterArrival;
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Facts> attacks = new ArrayList<>();
    private final List<Boolean> forced = new ArrayList<>();
    private long t = 10;
    private short nextTransaction = -3;

    PacketOrderFactsTest() {
        ctx.addAttackListener((p, a) -> {
            Facts f = new Facts();
            f.swung = a.swung;
            f.afterEntityAction = a.afterEntityAction;
            f.ackedAfterArrival = p.latency().ackedSequence() != a.ackedSequenceAtArrival;
            f.answeredAfterArrival = p.teleportAnswers() != a.teleportAnswersAtArrival;
            attacks.add(f);
        });
        ctx.addTickListener((p, nanos) -> forced.add(p.rotationForcedThisTick()));
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.serverSpawnPlayer(2, FRONT, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -2, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientTransaction(3, 0, (short) -2, true);
        tick();
        tick();
        forced.clear();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void swing() {
        ctx.clientSwing(t++);
    }

    private void attack() {
        ctx.clientAttack(t++, FRONT);
    }

    private void action(int action) {
        ctx.clientEntityAction(t++, action);
    }

    private short serverTransaction() {
        short id = nextTransaction--;
        ctx.serverTransaction(t++, 0, id, false);
        return id;
    }

    @Test
    void swingCountsOnlyDirectlyBeforeTheAttack() {
        swing();
        attack();
        tick();
        attack();
        tick();
        swing();
        attack();
        attack();
        tick();
        swing();
        tick();
        attack();
        tick();
        swing();
        action(ConnectionEvents.ACTION_START_SPRINTING);
        attack();
        tick();
        assertEquals(6, attacks.size());
        assertTrue(attacks.get(0).swung, "C0A, C02");
        assertFalse(attacks.get(1).swung, "C02 alone");
        assertTrue(attacks.get(2).swung, "first of C0A, C02, C02");
        assertFalse(attacks.get(3).swung, "second of C0A, C02, C02");
        assertFalse(attacks.get(4).swung, "C0A in the previous tick");
        assertFalse(attacks.get(5).swung, "C0A, C0B, C02");
        assertEquals(4, ctx.clicks().attacksWithoutSwing());
    }

    @Test
    void onlyASlotSyncMayStandBetweenSwingAndAttack() {
        swing();
        ctx.clientHeldItemChange(t++, 2);
        attack();
        tick();
        swing();
        ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        attack();
        tick();
        swing();
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
        attack();
        tick();
        swing();
        ctx.clientHiddenAttack(t++, 99);
        attack();
        tick();
        assertEquals(4, attacks.size());
        assertTrue(attacks.get(0).swung, "C0A, C09, C02 (attackEntity syncs the slot)");
        assertFalse(attacks.get(1).swung, "C0A, C07, C02");
        assertFalse(attacks.get(2).swung, "C0A, C08, C02");
        assertFalse(attacks.get(3).swung, "C0A, hidden C02, C02: the swing was the hidden attack's");
        assertEquals(3, ctx.clicks().attacksWithoutSwing());
    }

    @Test
    void sprintAndSneakChangesComeAfterTheClicks() {
        swing();
        attack();
        action(ConnectionEvents.ACTION_STOP_SPRINTING);
        tick();
        swing();
        attack();
        tick();
        action(ConnectionEvents.ACTION_START_SNEAKING);
        swing();
        attack();
        tick();
        action(2); // leave bed: not sent from onUpdateWalkingPlayer
        swing();
        attack();
        tick();
        assertFalse(attacks.get(0).afterEntityAction, "vanilla: C0A, C02, C0B");
        assertFalse(attacks.get(1).afterEntityAction, "the C0B of the previous tick does not count");
        assertTrue(attacks.get(2).afterEntityAction, "C0B, C0A, C02");
        assertTrue(attacks.get(2).swung, "the swing after the C0B still counts");
        assertFalse(attacks.get(3).afterEntityAction, "other entity actions do not count");
    }

    @Test
    void answersBetweenAnAttackAndItsFlyingPacketAreRecorded() {
        short first = serverTransaction();
        ctx.clientTransaction(t++, 0, first, true);
        swing();
        attack();
        tick();
        short second = serverTransaction();
        swing();
        attack();
        ctx.clientTransaction(t++, 0, second, true);
        tick();
        assertFalse(attacks.get(0).ackedAfterArrival, "vanilla: the answer comes at the start of a frame");
        assertTrue(attacks.get(1).ackedAfterArrival, "answer after the attack, before the flying packet");
        assertFalse(attacks.get(1).answeredAfterArrival);
    }

    @Test
    void teleportAnswersAreCounted() {
        ctx.serverPlayerPosLook(t++, 3.5, 65, 3.5, 10F, 5F, 0);
        swing();
        attack();
        ctx.clientFlying(t++, true, 3.5, 65, 3.5, true, 10F, 5F, false);
        assertEquals(2, ctx.teleportAnswers(), "the join teleport and this one");
        tick();
        assertTrue(attacks.get(0).answeredAfterArrival);
    }

    @Test
    void serverRotationIsForcedUntilALaterTransactionIsAcknowledged() {
        tick();
        ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, 90F, 0F, 0);
        short after = serverTransaction();
        tick();
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 90F, 0F, false);
        tick();
        ctx.clientTransaction(t++, 0, after, true);
        tick();
        tick();
        assertEquals(Arrays.asList(false, true, true, true, false), forced);
    }

    @Test
    void relativeRotationAndRespawnAreServerRotations() {
        ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, 0F, 0F, 0x18);
        short a = serverTransaction();
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.clientTransaction(t++, 0, a, true);
        tick();
        tick();
        ctx.serverRespawn(t++);
        short b = serverTransaction();
        ctx.clientTransaction(t++, 0, b, true);
        tick();
        tick();
        assertEquals(Arrays.asList(true, false, true, false), forced);
    }

    @Test
    void manyUnansweredRotationsKeepEveryTickForced() {
        for (int i = 0; i < 40; i++) {
            ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, i, 0F, 0x18);
            serverTransaction();
            tick();
        }
        assertTrue(forced.stream().allMatch(f -> f));
        forced.clear();
        // The client catches up: every transaction is acknowledged.
        for (short id = -3; id > nextTransaction; id--) {
            ctx.clientTransaction(t++, 0, id, true);
        }
        tick();
        tick();
        assertEquals(Arrays.asList(true, false), forced);
    }
}
