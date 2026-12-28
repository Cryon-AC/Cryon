package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

import static com.rajozost.anticheat.core.combat.AttackCharge.FULL;
import static com.rajozost.anticheat.core.combat.AttackCharge.FULL_IF_ONE_TICK;
import static com.rajozost.anticheat.core.combat.AttackCharge.LOW;
import static com.rajozost.anticheat.core.combat.AttackCharge.LOW_IF_ONE_TICK;
import static com.rajozost.anticheat.core.combat.AttackCharge.UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The charge rules of {@link AttackCharge} against hand-made packet sequences. */
class AttackChargeTest {

    private static final int SWORD = 267 << 16;
    private static final int OTHER_SWORD = 267 << 16;
    private static final int AXE = 275 << 16;
    private static final int BREAD = 297 << 16;

    /** A player with ViaVersion's attack speed, a sword in slot 0 held, everything acked up to {@code acked}. */
    private static AttackCharge settled(int acked) {
        AttackCharge c = new AttackCharge();
        c.viaAttackSpeed(20.0F);
        c.newPlayer(0);
        c.ownAttributes(0);
        c.onServerHeldItemChange(0, 0);
        c.slotItem(0, 36, SWORD);
        c.slotItem(0, 37, OTHER_SWORD);
        c.slotItem(0, 38, AXE);
        c.slotItem(0, 39, BREAD);
        for (int slot = 40; slot <= 44; slot++) {
            c.slotItem(0, slot, ConnectionEvents.ITEM_EMPTY);
        }
        c.onWindowItems(0, 0);
        for (int i = 0; i < 8; i++) {
            c.onTickEnd(acked);
        }
        return c;
    }

    @Test
    void attackSpeedFourNeedsFiveTicksSinceTheLastReset() {
        AttackCharge c = new AttackCharge();
        c.newPlayer(0);
        c.onTickEnd(1);
        // The new player's first tick may have reset the ticker (its hand was empty before).
        for (int i = 0; i < 4; i++) {
            c.onTickEnd(1);
        }
        assertEquals(UNKNOWN, c.onAttack(1), "ticker 4 after the new player's tick 1: 4.5 / 5 is not above 0.9");
        assertEquals(LOW_IF_ONE_TICK, c.onAttack(1), "a second attack in the same tick");
        for (int i = 0; i < 5; i++) {
            c.onTickEnd(1);
        }
        assertEquals(FULL, c.onAttack(1), "5 ticks after the last attack");
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "1 tick after the last attack");
        for (int i = 0; i < 4; i++) {
            c.onTickEnd(1);
        }
        assertEquals(UNKNOWN, c.onAttack(1), "4 ticks after the last attack");
    }

    @Test
    void aModernServersSwordNeedsElevenTicksSinceTheLastReset() {
        AttackCharge c = new AttackCharge();
        c.newPlayer(0);
        for (int i = 0; i < 20; i++) {
            c.onTickEnd(1);
        }
        c.attackSpeed(1.6D);
        assertEquals(FULL, c.onAttack(1));
        for (int i = 0; i < 10; i++) {
            c.onTickEnd(1);
        }
        assertEquals(UNKNOWN, c.onAttack(1), "ticker 10: 10.5 / 12.5 is 0.84");
        for (int i = 0; i < 11; i++) {
            c.onTickEnd(1);
        }
        assertEquals(FULL, c.onAttack(1), "ticker 11: 11.5 / 12.5 is 0.92");
        c.attackSpeed(4.0D);
        for (int i = 0; i < 4; i++) {
            c.onTickEnd(1);
        }
        assertEquals(UNKNOWN, c.onAttack(1), "4.5 / 5 is not above 0.9");
    }

    @Test
    void viaAttackSpeedChargesInOneTickOnceTheClientHasIt() {
        AttackCharge c = new AttackCharge();
        c.viaAttackSpeed(20.0F);
        c.newPlayer(0);
        c.ownAttributes(0);
        c.onTickEnd(0);
        assertEquals(UNKNOWN, c.onAttack(0), "the own S20 is not acked: speed 4, and the respawn reset is pending");
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "the new player may have been made just before the previous tick");
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1));
        assertEquals(LOW_IF_ONE_TICK, c.onAttack(1));
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "ticker 1 at speed 20");
    }

    @Test
    void aRespawnForgetsTheAttackSpeed() {
        AttackCharge c = settled(1);
        assertEquals(FULL, c.onAttack(1));
        c.newPlayer(5);
        for (int i = 0; i < 3; i++) {
            c.onTickEnd(6);
        }
        assertEquals(UNKNOWN, c.onAttack(6), "speed 4 again until the new player's own S20, 3 ticks after an attack");
        c.ownAttributes(6);
        c.onTickEnd(7);
        c.onTickEnd(7);
        assertEquals(FULL, c.onAttack(7));
    }

    @Test
    void durabilityIsTheSameItemAndABrokenSwordIsNot() {
        AttackCharge c = settled(1);
        assertEquals(FULL, c.onAttack(1));
        c.slotItem(0, 36, SWORD);
        c.onSetSlot(0, 36, 2);
        c.onTickEnd(2);
        assertEquals(FULL, c.onAttack(2), "a durability update keeps the item");
        c.onTickEnd(3);
        c.slotItem(0, 36, ConnectionEvents.ITEM_EMPTY);
        c.onSetSlot(0, 36, 3);
        assertEquals(UNKNOWN, c.onAttack(3), "may have been processed before the previous player tick");
        c.onTickEnd(4);
        assertEquals(UNKNOWN, c.onAttack(4), "may have been processed between the last two flying packets");
        c.onTickEnd(4);
        assertEquals(FULL, c.onAttack(4), "processed before the flying packet before the previous one");
    }

    @Test
    void aSlotNotHeldDoesNotMatter() {
        AttackCharge c = settled(1);
        c.slotItem(0, 38, ConnectionEvents.ITEM_EMPTY);
        c.onSetSlot(0, 38, 1);
        assertEquals(FULL, c.onAttack(1));
        c.onSetSlot(0, 36, 1);
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "an S2F for the held slot without its item");
    }

    @Test
    void anotherWindowMakesTheHotbarUnknown() {
        AttackCharge c = settled(1);
        c.onSetSlot(5, 30, 1);
        c.onTickEnd(2);
        assertEquals(UNKNOWN, c.onAttack(2));
        c.onTickEnd(2);
        c.onTickEnd(2);
        assertEquals(FULL, c.onAttack(2));
        c.onTickEnd(2);
        c.onHeldItemChange(1);
        assertEquals(UNKNOWN, c.onAttack(2), "both slots unknown: the switch may change the item");
    }

    @Test
    void aSwitchToTheSameItemKeepsTheCharge() {
        AttackCharge c = settled(1);
        c.onHeldItemChange(1);
        assertEquals(FULL, c.onAttack(1), "two swords are the same item");
        c.onTickEnd(1);
        c.onHeldItemChange(2);
        assertEquals(UNKNOWN, c.onAttack(1), "sword to axe: the switch may be from the previous tick's keys");
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "reset at the end of the switch's player tick");
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1));
    }

    @Test
    void aMissOrAnAbortResets() {
        AttackCharge c = settled(1);
        c.onSwing();
        assertEquals(FULL_IF_ONE_TICK, c.onAttack(1), "a swing before the attack: a miss of an earlier tick, if any");
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1));
        c.onTickEnd(1);
        // Released after digging: the abort comes after the tick's attacks (continueAttack runs last).
        c.onDigging(ConnectionEvents.DIG_ABORT);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "speed 20: a reset in the previous tick is charged again");
        c.onTickEnd(1);
        c.onDigging(ConnectionEvents.DIG_ABORT);
        assertEquals(FULL_IF_ONE_TICK, c.onAttack(1), "no abort comes before an attack of its tick");
        c.onTickEnd(1);
        // 26.3+: a teleport while digging aborts in the packet handler, before the tick's clicks.
        c.teleportAborts(true);
        c.onDigging(ConnectionEvents.DIG_ABORT);
        assertEquals(UNKNOWN, c.onAttack(1), "an abort earlier in the tick");
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1));

        AttackCharge slow = new AttackCharge();
        slow.newPlayer(0);
        for (int i = 0; i < 8; i++) {
            slow.onTickEnd(1);
        }
        slow.onDigging(ConnectionEvents.DIG_ABORT);
        for (int i = 0; i < 4; i++) {
            slow.onTickEnd(1);
        }
        assertEquals(UNKNOWN, slow.onAttack(1), "speed 4: ticker 4 after an abort");
        AttackCharge slow2 = new AttackCharge();
        slow2.newPlayer(0);
        for (int i = 0; i < 8; i++) {
            slow2.onTickEnd(1);
        }
        slow2.onSwing();
        for (int i = 0; i < 5; i++) {
            slow2.onTickEnd(1);
        }
        assertEquals(FULL, slow2.onAttack(1), "speed 4: ticker 5 after a miss");
    }

    @Test
    void aUseThatMayConsumeStaysOpenUntilTheNextAttack() {
        AttackCharge c = settled(1);
        c.onHeldItemChange(3);
        c.onTickEnd(1);
        c.onTickEnd(1);
        c.onPlace(ConnectionEvents.PLACE_FACE_USE_ITEM, ConnectionEvents.USE_CONSUME);
        for (int i = 0; i < 40; i++) {
            c.onTickEnd(1);
        }
        assertEquals(UNKNOWN, c.onAttack(1), "eating may have completed, unseen");
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "the completion may change the hand at the end of the attack's tick");
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1));

        c.onPlace(ConnectionEvents.PLACE_FACE_USE_ITEM, ConnectionEvents.USE_CONSUME);
        c.onTickEnd(1);
        c.onDigging(ConnectionEvents.DIG_RELEASE_USE_ITEM);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "released before it completed");
    }

    @Test
    void aSwordUseOrAPlacedBlock() {
        AttackCharge c = settled(1);
        c.onPlace(ConnectionEvents.PLACE_FACE_USE_ITEM, ConnectionEvents.USE_BLOCK);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "a sword stays in the hand");
        c.onPlace(1, ConnectionEvents.USE_UNKNOWN);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "a sword on a block face places nothing");
        c.onTickEnd(1);
        c.onHeldItemChange(2);
        c.onTickEnd(1);
        c.onTickEnd(1);
        c.onPlace(1, ConnectionEvents.USE_UNKNOWN);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "an axe on a block face stays");
        c.onTickEnd(1);
        c.onHeldItemChange(3);
        c.onTickEnd(1);
        c.onTickEnd(1);
        c.onPlace(1, ConnectionEvents.USE_UNKNOWN);
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1), "an item that is not kept may be placed from the hand");
        c.onTickEnd(1);
        c.onTickEnd(1);
        c.onPlace(1, ConnectionEvents.USE_UNKNOWN);
        assertEquals(FULL_IF_ONE_TICK, c.onAttack(1), "placed in the attack's tick: the ticker sees it at its end");
    }

    @Test
    void aSpanOfOneTickSettlesTheVerdict() {
        assertEquals(FULL, AttackCharge.settle(FULL, 3));
        assertEquals(UNKNOWN, AttackCharge.settle(UNKNOWN, 0));
        assertEquals(FULL, AttackCharge.settle(FULL_IF_ONE_TICK, 0));
        assertEquals(UNKNOWN, AttackCharge.settle(FULL_IF_ONE_TICK, 1));
        assertEquals(LOW, AttackCharge.settle(LOW_IF_ONE_TICK, 0));
        assertEquals(UNKNOWN, AttackCharge.settle(LOW_IF_ONE_TICK, 1));
    }

    @Test
    void dropsChangeTheHand() {
        AttackCharge c = settled(1);
        c.onDigging(ConnectionEvents.DIG_DROP_STACK);
        c.onTickEnd(1);
        assertEquals(UNKNOWN, c.onAttack(1));
        c.onTickEnd(1);
        c.onTickEnd(1);
        c.onDigging(ConnectionEvents.DIG_DROP_ITEM);
        c.onTickEnd(1);
        c.onTickEnd(1);
        assertEquals(FULL, c.onAttack(1), "the hand is empty: nothing to drop");
    }

    @Test
    void manyServerChangesStayBounded() {
        AttackCharge c = settled(1);
        for (int i = 0; i < 100; i++) {
            c.onSetSlot(0, 36, 10 + 2L * i);
        }
        c.onTickEnd(5);
        c.onTickEnd(5);
        assertEquals(FULL, c.onAttack(5), "none processed yet");
        c.onTickEnd(50);
        assertEquals(UNKNOWN, c.onAttack(50));
        c.onTickEnd(300);
        c.onTickEnd(300);
        c.onTickEnd(300);
        assertEquals(FULL, c.onAttack(300));
    }
}
