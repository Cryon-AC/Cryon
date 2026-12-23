package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PacketOrderA/B on hand-written 1.8.9 tick contents. */
class PacketOrderChecksTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final PacketOrderChecks checks = new PacketOrderChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    PacketOrderChecksTest() {
        ctx.addDigListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addInteractListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.clientTransaction(2, 0, (short) -1, true); // it has processed the join
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void swing() {
        ctx.clientSwing(t);
    }

    private void attack(int id) {
        ctx.clientSwing(t);
        ctx.clientAttack(t, id);
    }

    private void dig(int action, int x, int y, int z) {
        ctx.clientDigging(t, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t, x, y, z, 1, 0, 0);
        }
    }

    private void place(int x, int y, int z) {
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, x, y, z, 8, 16, 8);
    }

    private void use() {
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void vanillaTicksPass() {
        for (int i = 0; i < 20; i++) {
            // clickMouse on a block, then the held button: swing, START, swing.
            swing();
            dig(ConnectionEvents.DIG_START, 1, 63, 1);
            swing();
            tick();
            // Held button: progress swings, FINISH with its swing.
            swing();
            tick();
            dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
            swing();
            tick();
            // Attack, then right click on the same player (blockhit: C02 interact + use), then use alone.
            attack(7);
            ctx.clientInteractEntity(t, 7, true, 0.1F, 1.0F, 0.2F);
            ctx.clientInteractEntity(t, 7, false, 0F, 0F, 0F);
            use();
            tick();
            // Dig then right click the same block (instant break, stale pick), and block click + use.
            swing();
            dig(ConnectionEvents.DIG_START, 2, 63, 1);
            place(2, 63, 1);
            use();
            tick();
            // ABORT names the old block next to a START on the new one.
            dig(ConnectionEvents.DIG_ABORT, 2, 63, 1);
            swing();
            dig(ConnectionEvents.DIG_START, 3, 63, 1);
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(100, checks.judgedTargetTicks());
        assertEquals(80, checks.judgedDigTicks());
    }

    @Test
    void entityAndBlockInOneTickFail() {
        // Aura hits while Scaffold clicks a block in the same tick.
        for (int i = 0; i < 2; i++) {
            attack(7);
            place(0, 63, i);
            tick();
        }
        // Aura hits while Nuker digs.
        swing();
        dig(ConnectionEvents.DIG_START, 4, 63, 4);
        attack(8);
        tick();
        assertEquals(3, count(CheckType.PACKETORDER_A));
        assertTrue(raised.get(0).detail.contains("attacked entity 7 and clicked block"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void twoEntitiesOrBlocksAcrossKindsFail() {
        attack(7);
        ctx.clientInteractEntity(t, 9, false, 0F, 0F, 0F);
        tick();
        swing();
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        place(5, 63, 5);
        tick();
        assertEquals(2, count(CheckType.PACKETORDER_A));
        // Same-kind pairs belong to KillAuraB, NukerA and FastPlaceB.
        attack(7);
        attack(9);
        tick();
        place(1, 63, 1);
        place(2, 63, 1);
        tick();
        assertEquals(2, count(CheckType.PACKETORDER_A));
    }

    @Test
    void digWithoutSwingFails() {
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
        tick();
        // Swing after the flying (next tick) does not count for the tick before.
        dig(ConnectionEvents.DIG_START, 2, 63, 1);
        tick();
        swing();
        tick();
        assertEquals(3, count(CheckType.PACKETORDER_B));
        assertTrue(raised.get(1).confirmed);
        // ABORT and release are not judged.
        dig(ConnectionEvents.DIG_ABORT, 2, 63, 1);
        dig(ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0, 0);
        tick();
        assertEquals(3, checks.judgedDigTicks());
    }

    private void slot(int slot) {
        ctx.clientHeldItemChange(t, slot);
    }

    @Test
    void vanillaSlotSyncsPass() {
        for (int i = 0; i < 30; i++) {
            // updateController at the tick start, then the syncs of a swing+attack, a use, a release.
            slot(i % 9);
            attack(2);
            tick();
            swing();
            slot((i + 1) % 9);
            ctx.clientAttack(t, 2);
            slot((i + 2) % 9);
            use();
            tick();
            slot((i + 3) % 9);
            use();
            tick();
            slot((i + 4) % 9);
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            tick();
            // Right click on an entity: sync, INTERACT_AT, INTERACT.
            swing();
            slot((i + 5) % 9);
            ctx.clientInteractEntity(t, 2, true, 0F, 1F, 0.4F);
            ctx.clientInteractEntity(t, 2, false, 0F, 0F, 0F);
            tick();
        }
        assertEquals(0, count(CheckType.PACKETORDER_C), raised.toString());
        assertTrue(checks.judgedSlotTicks() > 0);
    }

    @Test
    void switchAndBackFails() {
        // NoSlow switch: C09 to the next slot and straight back every tick while eating.
        use();
        tick();
        for (int i = 0; i < 4; i++) {
            slot(1);
            slot(0);
            tick();
        }
        assertEquals(4, checks.failures(CheckType.PACKETORDER_C));
        assertTrue(count(CheckType.PACKETORDER_C) > 0);
    }

    @Test
    void swapAfterSwingFails() {
        // AutoBlock swap after the hit: swing, attack, C09 other, C09 back, C08.
        attack(2);
        slot(3);
        slot(0);
        use();
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    /** A module puts its item back a tick after it used or hit with another one. */
    @Test
    void slotChangeInTheTickAfterAClickFails() {
        for (int i = 0; i < 2; i++) {
            slot(5);
            use();
            tick();
            slot(0);
            tick();
            tick();
        }
        assertEquals(2, checks.failures(CheckType.PACKETORDER_C), raised.toString());
        assertTrue(raised.get(1).confirmed);
        slot(3);
        attack(2);
        tick();
        slot(0);
        tick();
        assertEquals(3, checks.failures(CheckType.PACKETORDER_C));
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        tick();
        slot(4);
        tick();
        assertEquals(4, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void slotChangeAfterAClickThatAClientCanSendPasses() {
        for (int i = 0; i < 20; i++) {
            int s = i % 4;
            // The key of the tick after the click: sent at the start of the one after that, or by its own click.
            attack(2);
            tick();
            tick();
            slot(s + 1);
            tick();
            attack(2);
            tick();
            slot(s + 2);
            use();
            tick();
            // The held button on a block with its delay left: the sync and a swing.
            slot(s + 3);
            swing();
            tick();
            // The server changed it.
            use();
            tick();
            ctx.serverHeldItemChange(t, 8);
            slot(s);
            tick();
            // A teleport or a stall between them.
            use();
            tick();
            t += 60 * MS;
            slot(s + 1);
            tick();
            tick();
        }
        assertEquals(0, count(CheckType.PACKETORDER_C), raised.toString());
        assertTrue(checks.judgedFirstSlots() > 0);
    }

    @Test
    void slotBeforeDropFails() {
        swing();
        slot(4);
        ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void slotSyncOfAHiddenAttackPasses() {
        // Hotbar key and a click on a guard clone that peeked out: C0A, C09, C02 (hidden from the checks).
        swing();
        slot(3);
        ctx.clientHiddenAttack(t, 99);
        tick();
        // The same, then a right click in the tick: C0A, C09, hidden C02, C08.
        swing();
        slot(4);
        ctx.clientHiddenAttack(t, 99);
        use();
        tick();
        // A 1.21.11+ client's key of a spear and its stab, after another action of the tick.
        swing();
        slot(6);
        ctx.clientHiddenAttack(t, ConnectionEvents.STAB);
        tick();
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C), raised.toString());
        // A lone slot change after other actions still fails.
        swing();
        slot(5);
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void instantBreakDoesNotEndSlotJudging() {
        // Tall grass breaks at once: no ABORT or FINISH follows its START.
        swing();
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, 1, 64, 1, 31, 0, 0);
        tick();
        for (int i = 0; i < 8; i++) {
            tick();
        }
        swing();
        slot(5);
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void heldButtonOnABlockIsNotJudged() {
        // onPlayerDamageBlock syncs without a packet while mining (and 5 ticks after a break).
        swing();
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        swing();
        tick();
        for (int i = 0; i < 3; i++) {
            swing();
            slot(i + 1);
            swing();
            tick();
        }
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
        swing();
        tick();
        swing();
        slot(6);
        swing();
        tick();
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C));
    }

    /** blockHitDelay counts only on a block: the held button goes off it after a break, and back on much later. */
    @Test
    void heldButtonBackOnABlockLongAfterABreakPasses() {
        swing();
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        swing();
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
        swing();
        for (int i = 0; i < 20; i++) {
            tick();
        }
        for (int i = 0; i < 4; i++) {
            // The wheel: one notch synced at the tick start, the next by onPlayerDamageBlock, which then swings.
            slot(i);
            slot(i + 1);
            swing();
            tick();
        }
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C), raised.toString());
        // Not after a click of the tick, which synced the slot already (a swap back between an attack and its swing).
        ctx.clientAttack(t, 2);
        slot(5);
        swing();
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
        // Nor there and back in one tick, or without the swing.
        slot(4);
        slot(6);
        slot(4);
        swing();
        tick();
        slot(6);
        slot(5);
        tick();
        assertEquals(3, checks.failures(CheckType.PACKETORDER_C));
        // The delay's fifth and last tick, then none is left.
        slot(1);
        slot(2);
        swing();
        tick();
        assertEquals(3, checks.failures(CheckType.PACKETORDER_C));
        slot(3);
        slot(4);
        swing();
        tick();
        assertEquals(4, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void switchingBackInTheTickOfTheBreakFails() {
        // Silent AutoTool: C09 to the tool, FINISH, C09 back, all in one tick. The held-button exception does not
        // cover it: onPlayerDamageBlock syncs before it sends FINISH and nothing after it in the tick syncs.
        ctx.serverTransaction(t, 0, (short) -1, false);
        ctx.clientTransaction(t, 0, (short) -1, true); // the join is processed
        tick();
        tick();
        for (int i = 0; i < 3; i++) {
            slot(3);
            swing();
            dig(ConnectionEvents.DIG_START, i, 63, 1);
            swing();
            tick();
            tick();
            slot(4);
            dig(ConnectionEvents.DIG_FINISH, i, 63, 1);
            swing();
            slot(3);
            tick();
        }
        assertEquals(3, checks.failures(CheckType.PACKETORDER_C), raised.toString());
    }

    /** runTick reads the wheel and the hotbar keys before its clicks, and a use sets rightClickDelayTimer to 4. */
    @Test
    void slotChangeBetweenTwoClicksOfATickFails() {
        tick();
        attack(7);
        swing();
        slot(3); // attackEntity syncs the slot after clickMouse's swing
        ctx.clientAttack(t, 7);
        tick();
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C), raised.toString());
        slot(4);
        use();
        slot(5);
        use();
        tick();
        assertEquals(2, checks.failures(CheckType.PACKETORDER_C), raised.toString());
    }

    @Test
    void oneSlotChangeBeforeTheClicksPasses() {
        tick();
        for (int i = 0; i < 20; i++) {
            slot(i % 9);
            attack(7);
            attack(7);
            use();
            use();
            tick();
        }
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C), raised.toString());
    }

    /** Attack, pick block (middleClickMouse changes the slot), then the held use button: vanilla. */
    @Test
    void pickBlockBetweenAttackAndHeldUsePasses() {
        tick();
        attack(7);
        slot(3);
        use();
        tick();
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C), raised.toString());
    }
}
