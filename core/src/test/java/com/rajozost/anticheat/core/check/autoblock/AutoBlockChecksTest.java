package com.rajozost.anticheat.core.check.autoblock;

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

/** AutoBlockA/B on hand-written 1.8.9 block/unblock sequences and on aura AutoBlock modes. */
class AutoBlockChecksTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoBlockChecks checks = new AutoBlockChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    AutoBlockChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void attack(int id) {
        ctx.clientSwing(t);
        ctx.clientAttack(t, id);
    }

    private void block() {
        ctx.traceItemUse(t, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void release() {
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void vanillaBlockHitsPass() {
        for (int i = 0; i < 30; i++) {
            // Blockhit: attack then block in one tick, hold the block, release in a tick of its own.
            attack(7);
            block();
            tick();
            tick();
            tick();
            release();
            tick();
            // Click a block with the sword: block click, then the use that starts the block, in one tick.
            ctx.clientBlockPlace(t, 1);
            ctx.placeTarget(t, 1, 63, 1, 8, 16, 8);
            block();
            tick();
            release();
            tick();
            // Several buffered right clicks in one tick (rightClickMouse per press).
            block();
            block();
            tick();
            release();
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(30 * 5, checks.judgedClicks());
        assertEquals(30 * 3, checks.judgedTicks());
    }

    @Test
    void reblockWhileBlockingFails() {
        // Aura "packet" AutoBlock: re-sends the block after every hit without unblocking.
        block();
        tick();
        for (int i = 0; i < 3; i++) {
            tick();
            block();
            tick();
        }
        assertEquals(3, count(CheckType.AUTOBLOCK_A));
        assertEquals(0, count(CheckType.AUTOBLOCK_B));
        assertTrue(raised.get(0).detail.contains("sword block"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
        // A block click on a block while blocking fails too.
        tick();
        ctx.clientBlockPlace(t, 1);
        tick();
        assertEquals(4, count(CheckType.AUTOBLOCK_A));
    }

    @Test
    void clickOnTheSlotInHandDoesNotHideTheBlock() {
        // Up to 1.8.9 the inventory key's own tick releases the item: no click while it is in use.
        block();
        tick();
        ctx.clientWindowClick(t, 0, 36 + ctx.hand().heldSlot(), 2, 3);
        tick();
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    @Test
    void useEndedWithoutPacketPasses() {
        block();
        tick();
        // Slot change ends the use on the client without a C07.
        ctx.clientHeldItemChange(t, 1);
        tick();
        block();
        tick();
        // The server replaced the stack in hand (durability, ItemUseFix): the client ends the use on its own.
        ctx.serverSetSlot(t, 0, 36 + ctx.hand().heldSlot());
        tick();
        block();
        tick();
        assertEquals(0, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    @Test
    void releaseAndBlockInOneTickFail() {
        block();
        tick();
        // Aura AutoBlock around its hit: unblock, attack, block in one tick (attack is AutoBlockC's).
        for (int i = 0; i < 2; i++) {
            release();
            attack(7);
            block();
            tick();
        }
        release();
        tick();
        // NoSlow "switch": block, then release before the flying.
        block();
        release();
        tick();
        assertEquals(3, count(CheckType.AUTOBLOCK_B));
        assertTrue(raised.get(0).detail.contains("released its item (C07) and then"), raised.get(0).detail);
        assertTrue(raised.get(2).detail.contains("and then released"), raised.get(2).detail);
        assertEquals(0, count(CheckType.AUTOBLOCK_A));
    }

    @Test
    void reblockAfterAClickThatCannotMoveTheSwordFails() {
        ctx.clientHeldItemChange(t, 0);
        block();
        tick();
        ctx.clientWindowClick(t, 0, 12, 0, 0); // main inventory: the sword stays in hand (review 2026-12-20)
        ctx.clientCloseWindow(t, 0);
        attack(7);
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    @Test
    void reblockBeforeTheDurabilityUpdateIsProcessedFails() {
        block();
        tick();
        ctx.serverTransaction(t, 0, (short) -7, false);
        ctx.serverSetSlot(t, 0, 36); // the hit's durability update; the client has not answered -7 yet
        attack(7);
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
        ctx.clientTransaction(t, 0, (short) -7, true);
        tick();
        attack(7);
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }
    /** A block that begins while the packet of the last hit is on its way goes on until the client has it. */
    @Test
    void blockBehindADurabilityUpdateGoesOnUntilItIsProcessed() {
        ctx.clientHeldItemChange(t, 0);
        tick();
        ctx.serverTransaction(t, 0, (short) -7, false);
        ctx.serverSetSlot(t, 0, 36);
        block();
        tick();
        attack(7);
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
        // Answered: the packet may have ended the block, and a held key blocks again.
        ctx.clientTransaction(t, 0, (short) -7, true);
        block();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    /** The server changed the stack in another slot, and the client switched to it before the packet arrived. */
    @Test
    void blockInASlotWhoseStackIsBeingReplacedEndsWithThatPacket() {
        ctx.clientHeldItemChange(t, 0);
        tick();
        ctx.serverTransaction(t, 0, (short) -7, false);
        ctx.serverSetSlot(t, 0, 38);
        ctx.clientHeldItemChange(t, 2);
        block();
        tick();
        ctx.clientTransaction(t, 0, (short) -7, true);
        tick();
        block();
        tick();
        assertEquals(0, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    private void draw() {
        ctx.traceItemUse(t, ConnectionEvents.USE_BOW);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    /** The worn bow of the last shot comes late, in the middle of the next draw: the held key draws again. */
    @Test
    void aWornBowEndsTheNextDraw() {
        ctx.clientHeldItemChange(t, 0);
        draw();
        tick();
        tick();
        release();
        tick();
        ctx.serverTransaction(t, 0, (short) -7, false);
        ctx.serverSetSlot(t, 0, 36);
        ctx.serverTransaction(t, 0, (short) -8, false);
        draw();
        tick();
        tick();
        ctx.clientTransaction(t, 0, (short) -7, true);
        ctx.clientTransaction(t, 0, (short) -8, true);
        tick();
        draw();
        tick();
        assertEquals(0, count(CheckType.AUTOBLOCK_A), raised.toString());
        // No other bow came since: the second draw goes on.
        tick();
        draw();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }

    /**
     * A key takes the client to another slot, which ends the draw, and an {@code S09} back before it reports that: only
     * the click tells.
     */
    @Test
    void theServersSlotMayHideASwitch() {
        ctx.clientHeldItemChange(t, 0);
        draw();
        tick();
        ctx.serverTransaction(t, 0, (short) -7, false);
        ctx.serverHeldItemChange(t, 0);
        draw(); // before the S09 can have come: the draw goes on
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
        ctx.clientTransaction(t, 0, (short) -7, true);
        draw();
        tick();
        assertEquals(1, count(CheckType.AUTOBLOCK_A), raised.toString());
    }
}
