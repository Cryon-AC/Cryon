package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.SureUse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoBlockC on hand-written packet sequences of a sword block-hitting player. */
class AutoBlockTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private short nextTransaction = -1;

    AutoBlockTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverTransaction(2, 0, nextTransaction, false);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.clientTransaction(3, 0, nextTransaction--, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
    }

    private void block() {
        ctx.traceItemUse(t++, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void release() {
        ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }

    private long failures() {
        return checks.failures(CheckType.AUTOBLOCK_C);
    }

    @Test
    void vanillaBlockHitsPass() {
        for (int i = 0; i < 50; i++) {
            attack();
            block();      // attack, then block in the same tick
            tick();
            tick();
            release();    // the release tick drops the clicks
            tick();
        }
        assertEquals(0, failures(), raised.toString());
        assertEquals(50, checks.judged(CheckType.AUTOBLOCK_C));
    }

    @Test
    void attackWhileBlockingInCreativeIsNotJudgedAsStillBlocking() {
        // The creative client swaps the stack in hand itself, which ends the block without a C07.
        ctx.serverGameMode(t++, 1);
        ctx.serverTransaction(t++, 0, nextTransaction, false);
        ctx.clientTransaction(t++, 0, nextTransaction--, true);
        tick();
        block();
        tick();
        attack();
        tick();
        assertEquals(0, failures(), raised.toString());
        // A release in the attack's tick is still a packet-order fact.
        block();
        tick();
        attack();
        release();
        tick();
        assertEquals(1, failures());
    }

    @Test
    void attackWhileBlockingFails() {
        block();
        tick();
        attack();
        tick();
        attack();
        tick();
        assertEquals(2, failures());
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void releaseAttackBlockInOneTickFails() {
        block();
        tick();
        release();
        attack();
        block();
        tick();
        assertEquals(1, failures());
    }

    @Test
    void attackAfterUseInSameTickFails() {
        block();
        attack();
        tick();
        assertEquals(1, failures());
    }

    @Test
    void serverReplacingTheSwordEndsTheBlock() {
        block();
        tick();
        ctx.serverSetSlot(t++, 0, 36);  // durability update of the held sword (slot 0)
        ctx.clientHeldItemChange(t++, 0);
        tick();
        attack();
        tick();
        assertEquals(0, failures());
    }

    @Test
    void useRacingAServerEndIsNotJudged() {
        ctx.serverSetSlot(t++, 0, 36);  // written before the block, processed by the client after it
        block();
        tick();
        attack();
        tick();
        assertEquals(0, failures());
    }

    private void eat() {
        ctx.traceItemUse(t++, ConnectionEvents.USE_CONSUME);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    /** One server tick: a transaction the client answers at once. */
    private void serverTick() {
        ctx.serverTransaction(t++, 0, nextTransaction, false);
        ctx.clientTransaction(t++, 0, nextTransaction--, true);
    }

    @Test
    void attackWhileEatingFails() {
        attack();
        eat();        // attack, then the right click in the same tick: vanilla
        tick();
        serverTick();
        assertEquals(0, failures(), raised.toString());
        attack();     // runTick drops attack clicks while the item is in use
        tick();
        assertEquals(1, failures(), raised.toString());
        assertTrue(raised.get(0).detail.contains("eating"), raised.toString());
        release();
        tick();
        attack();
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    @Test
    void attackAfterTheMealIsNotJudged() {
        eat();
        tick();
        for (int i = 0; i < SureUse.CONSUME_TRANSACTIONS; i++) {
            serverTick();
            tick();
        }
        attack();     // the server cannot have finished the 32 ticks yet
        tick();
        assertEquals(1, failures(), raised.toString());
        serverTick();
        attack();     // the client may have processed the S19 that ended the meal
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    /** The server counts a meal in the client's ticks: after a stall they come at once, and it ends sooner (#469). */
    @Test
    void attackAfterTheServerFinishedTheMealIsNotJudged() {
        eat();
        tick();
        for (int i = 0; i < 24; i++) {
            serverTick();
            tick();
        }
        ctx.serverTransaction(t++, 0, nextTransaction, false);
        ctx.serverUseDone(t++);
        attack();     // the client has not answered what was written before the S19: it still eats
        tick();
        assertEquals(1, failures(), raised.toString());
        ctx.clientTransaction(t++, 0, nextTransaction--, true);
        attack();
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    @Test
    void attackWhileEatingAfterAServerEndIsNotJudged() {
        eat();
        tick();
        ctx.serverSetSlot(t++, 0, 36); // the server replaced the stack in hand (a plugin cancelled the meal)
        serverTick();
        attack();
        tick();
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void clicksThatCannotMoveTheSwordKeepTheBlock() {
        // Review 2026-12-20: one click anywhere in a window made the block invisible (any click "may move the sword").
        ctx.clientHeldItemChange(t++, 0);
        block();
        tick();
        ctx.clientWindowClick(t++, 0, 12, 0, 0); // a slot of the main inventory: the sword stays in hand
        ctx.clientCloseWindow(t++, 0);
        attack();
        tick();
        ctx.clientWindowClick(t++, 5, 12, 0, 0); // a window the server never opened: it ignores the click
        ctx.clientCloseWindow(t++, 5);
        attack();
        tick();
        ctx.clientWindowClick(t++, 0, 12, 4, 2); // number key 5 swaps slot 12 with hotbar slot 4, not the hand
        attack();
        tick();
        assertEquals(3, failures(), raised.toString());
    }

    @Test
    void clicksOnTheSwordDoNotEndTheBlock() {
        // Red team 2026-12-22: runTick releases the item in the tick that opens the inventory, so a click comes after a
        // C07; one click without effect on the server (mode 3 in survival) hid the whole block.
        ctx.clientHeldItemChange(t++, 2);
        block();
        tick();
        ctx.clientWindowClick(t++, 0, 38, 2, 3);
        ctx.clientCloseWindow(t++, 0);
        tick();
        attack();
        tick();
        assertEquals(1, failures(), raised.toString());
        release();
        ctx.clientWindowClick(t++, 0, 38, 0, 0);
        ctx.clientCloseWindow(t++, 0);
        tick();
        attack();
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    /** A meal of 30 server ticks; {@code end} is what makes the client's use look over, {@code attacks} what follows. */
    private void meal(Runnable end, boolean serverGoesOn, boolean attacks) {
        eat();
        tick();
        serverTick();
        ctx.serverSelfFlags(t++, 16);
        end.run();
        tick();
        for (int i = 0; i < 28; i++) {
            serverTick();
            if (i == 1 && !serverGoesOn) {
                ctx.serverSelfFlags(t++, 0);
            }
            if (attacks) {
                attack();
            }
            tick();
        }
        ctx.serverSetSlot(t++, 0, 36);
        ctx.serverSelfFlags(t++, 0);
        serverTick();
        serverTick();
        tick();
    }

    /** Another slot, held since the last tick, and back with the click: one server tick, so its meal goes on. */
    private void flickSlot() {
        ctx.clientHeldItemChange(t++, 1);
        ctx.clientSwing(t++);
        ctx.clientHeldItemChange(t++, 0);
        ctx.clientAttack(t++, TARGET);
    }

    @Test
    void attacksInMealsOnlyTheServerEatsFail() {
        ctx.clientHeldItemChange(t++, 0);
        meal(this::flickSlot, true, true);
        meal(this::flickSlot, true, true);
        assertEquals(0, failures(), raised.toString()); // luck so far
        meal(this::flickSlot, true, true);
        assertTrue(failures() > 20, "" + failures());
        assertTrue(raised.get(0).detail.contains("server still eats"), raised.get(0).detail);
    }

    @Test
    void attacksAfterAResentInventoryInMealsOnlyTheServerEatsFail() {
        Runnable resend = () -> {
            ctx.serverWindowItems(t++, 0);
            serverTick();
        };
        meal(resend, true, true);
        meal(resend, true, true);
        assertEquals(0, failures(), raised.toString());
        meal(resend, true, true);
        assertTrue(failures() > 20, "" + failures());
    }

    @Test
    void aFewLuckyFlicksAmongMealsPass() {
        ctx.clientHeldItemChange(t++, 0);
        for (int i = 0; i < 60; i++) {
            boolean luck = i % 5 == 2;
            meal(luck ? this::flickSlot : () -> { }, true, luck);
        }
        assertEquals(0, failures(), raised.toString());
    }

    /** A server whose own item-use fix ends a flicked meal early: those are meals too, and few of all of them. */
    @Test
    void luckyFlicksInMealsTheServerEndsEarlyPass() {
        ctx.clientHeldItemChange(t++, 0);
        for (int i = 0; i < 40; i++) {
            if (i % 8 < 5) {
                meal(() -> { }, true, false);
                continue;
            }
            eat();
            tick();
            serverTick();
            ctx.serverSelfFlags(t++, 16);
            flickSlot();
            tick();
            for (int k = 0; k < 7; k++) {
                serverTick();
                attack();
                tick();
            }
            ctx.serverSelfFlags(t++, 0);
            serverTick();
            serverTick();
            tick();
        }
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void attacksAfterAGivenUpMealPass() {
        ctx.clientHeldItemChange(t++, 0);
        for (int i = 0; i < 20; i++) {
            meal(this::release, false, i % 2 == 0);
            meal(() -> {
                ctx.clientHeldItemChange(t++, 1);
                tick();
                ctx.clientHeldItemChange(t++, 0);
            }, false, true);
        }
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void durabilityUpdateEndsTheBlockOnlyOnceTheClientMayHaveProcessedIt() {
        // Review 2026-12-20: the S2F after every hit dropped the block when written, a round trip too early.
        block();
        tick();
        short before = nextTransaction--;
        ctx.serverTransaction(t++, 0, before, false);
        ctx.serverSetSlot(t++, 0, 36); // the hit's durability update, written after transaction `before`
        attack();                     // `before` not answered: the S2F is surely not processed, the block goes on
        tick();
        assertEquals(1, failures(), raised.toString());
        ctx.clientTransaction(t++, 0, before, true);
        attack();                     // may have come in the frame that answered `before`: the block may be over
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    /** An {@code S09} to the slot in hand may take back a switch of the client's own, which ended the block. */
    @Test
    void theServersSlotMayHideASwitch() {
        ctx.clientHeldItemChange(t++, 0);
        block();
        tick();
        ctx.serverHeldItemChange(t++, 0);
        ctx.serverTransaction(t++, 0, nextTransaction, false);
        ctx.clientTransaction(t++, 0, nextTransaction--, true);
        attack();
        tick();
        assertEquals(0, failures(), raised.toString());
        block();
        tick();
        attack();
        tick();
        assertEquals(1, failures(), raised.toString());
    }
}
