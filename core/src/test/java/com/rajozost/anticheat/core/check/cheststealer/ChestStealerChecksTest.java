package com.rajozost.anticheat.core.check.cheststealer;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ChestStealerA/B on hand-written window sequences. */
class ChestStealerChecksTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final ChestStealerChecks checks = new ChestStealerChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private short nextTransaction = -1;
    private int window = 1;

    ChestStealerChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        transaction();
        answer();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void transaction() {
        ctx.serverTransaction(t, 0, nextTransaction, false);
    }

    private void answer() {
        ctx.clientTransaction(t + MS, 0, nextTransaction--, true);
    }

    private void shift(int slot) {
        ctx.clientWindowClick(t, window, slot, 0, 1);
    }

    /** Opens a chest, the client handles it, then {@code ticks} ticks pass before the first shift-click. */
    private void open(int ticks) {
        // Right-click on the chest block, then the server opens it.
        ctx.clientBlockPlace(t, 2);
        ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
        openWindow(ticks);
    }

    /** Everything a stealer does, three times, in a window of this kind (null: the server did not say). */
    private long stealer(Boolean menu) {
        raised.clear();
        for (int i = 0; i < 3; i++) {
            if (menu != null) {
                ctx.serverWindowKind(t, menu);
            }
            ctx.serverChestSlots(t, 54);
            open(0);
            for (int slot = 0; slot < 54; slot++) {
                shift(slot * 31 % 54);
                if (slot % 6 == 5) {
                    tick();
                }
            }
            tick();
            ctx.clientCloseWindow(t, window);
            tick();
        }
        return raised.stream().filter(v -> v.confirmed).count();
    }

    /** Six chests of 27 whose first click comes in the next tick, on this slot. */
    private long firstClicks(int slot) {
        raised.clear();
        for (int i = 0; i < 6; i++) {
            ctx.clientBlockPlace(t, 2);
            ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
            ctx.serverChestSlots(t, 27);
            ctx.serverOpenWindow(t, window);
            transaction();
            tick();
            answer();
            shift(slot);
            tick();
            ctx.clientCloseWindow(t, window);
            tick();
        }
        return raised.stream().filter(v -> v.check == CheckType.CHESTSTEALER_A && v.confirmed).count();
    }

    @Test
    void aClickAtOnceUnderTheCursorIsAFinger() {
        // The cursor starts between the chest's last row and the player's first one.
        assertEquals(0L, firstClicks(22));
        assertEquals(0L, firstClicks(31));
        assertEquals(6L, checks.nearFirstClicks() / 2);
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(4L, firstClicks(0));
    }

    @Test
    void aPluginsMenuIsNotJudged() {
        assertEquals(0L, stealer(true));
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(stealer(false) > 0L);
        // The server names every window it opens itself: this one came from a plugin's own packet.
        assertEquals(0L, stealer(null));
        assertTrue(stealer(false) > 0L);
    }

    @Test
    void withoutWindowKindsEveryWindowIsJudged() {
        assertTrue(stealer(null) > 0L);
    }

    /** A window the server opens; {@link #open} clicks a block first. */
    private void openWindow(int ticks) {
        ctx.serverOpenWindow(t, window);
        transaction();
        tick();
        answer();
        for (int i = 0; i < ticks; i++) {
            tick();
        }
        shift(0);
        tick();
    }

    private void close() {
        ctx.clientCloseWindow(t, window);
        window = window % 100 + 1;
        tick();
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void humanFirstClicksPass() {
        for (int i = 0; i < 10; i++) {
            open(3 + i % 4);
            close();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(10, checks.windowsJudged());
    }

    @Test
    void instantFirstClicksFailAndThirdIsConfirmed() {
        open(0);
        close();
        open(1);
        close();
        open(0);
        close();
        assertEquals(3, count(CheckType.CHESTSTEALER_A));
        assertFalse(raised.get(1).confirmed);
        assertTrue(raised.get(2).confirmed);
    }

    /**
     * A second click on the chest left before its window came: the server opens it again, 1.8.8 closes the first window
     * before. The hand is on its way to a slot since the first.
     */
    @Test
    void aChestOpenedTwiceCountsFromTheFirstWindow() {
        for (int ticks = 0; ticks < 6; ticks++) {
            for (boolean closes : new boolean[] {false, true}) {
                long before = count(CheckType.CHESTSTEALER_A);
                ctx.clientBlockPlace(t, 2);
                ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
                ctx.serverOpenWindow(t, window);
                transaction();
                ctx.clientBlockPlace(t, 2);
                ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
                tick();
                answer();
                for (int i = 0; i < ticks; i++) {
                    tick();
                }
                if (closes) {
                    ctx.serverCloseWindow(t, window);
                }
                window++;
                ctx.serverOpenWindow(t, window);
                transaction();
                tick();
                answer();
                shift(0);
                tick();
                close();
                // One tick more than the ticks between: the first click comes at once after the second window.
                assertEquals(ticks < 1 ? before + 1 : before, count(CheckType.CHESTSTEALER_A), ticks + " " + closes + raised);
            }
        }
        assertEquals(12, checks.windowsJudged());
    }

    @Test
    void rightClickSpamIntoTheOpenedWindowIsNotJudged() {
        // Spam-right-clicking a crate or menu block: the next right click lands in the new screen at once.
        for (int i = 0; i < 5; i++) {
            ctx.clientBlockPlace(t, 2);
            ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
            ctx.serverOpenWindow(t, window);
            transaction();
            tick();
            answer();
            ctx.clientWindowClick(t, window, 13, 1, 0);
            tick();
            shift(0); // not the first click any more
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
        assertEquals(5, checks.rightFirstClicks());
    }

    @Test
    void npcAndCommandMenusAreNotJudged() {
        // An NPC menu (C02 interact, no block click) or a command: the server opens it at once, the player clicks.
        for (int i = 0; i < 5; i++) {
            openWindow(0);
            close();
        }
        // A block clicked long before does not count either.
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, 0, 63, 0, 8, 16, 8);
        for (int i = 0; i < 30; i++) {
            tick();
        }
        openWindow(0);
        close();
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
        assertEquals(0, checks.windowsJudged());
    }

    @Test
    void oneSlowWindowResets() {
        open(0);
        close();
        open(0);
        close();
        open(5);
        close();
        open(0);
        close();
        assertTrue(raised.stream().noneMatch(v -> v.confirmed), raised.toString());
    }

    @Test
    void humanShiftClickingPasses() {
        open(4);
        // Fast human: one or two different slots per tick, with butterfly repeats.
        for (int i = 1; i < 27; i += 2) {
            shift(i);
            shift(i);
            shift(i + 1);
            tick();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B));
    }

    @Test
    void shiftDoubleClickBurstIsExcused() {
        open(4);
        shift(3);
        tick();
        shift(3);
        tick();
        tick();
        // Release of the second press: every slot with the same item, in one frame.
        for (int s = 0; s < 27; s += 3) {
            shift(s);
        }
        tick();
        assertEquals(0, count(CheckType.CHESTSTEALER_B));
        // The excuse is used up: the next burst fails.
        for (int s = 1; s < 27; s += 3) {
            shift(s);
        }
        tick();
        assertEquals(1, count(CheckType.CHESTSTEALER_B));
    }

    @Test
    void stealerBurstFails() {
        open(4);
        for (int s = 1; s < 27; s++) {
            shift(s);
        }
        tick();
        open(4);
        tick();
        for (int s = 0; s < 4; s++) {
            shift(s + 5);
        }
        tick();
        tick();
        assertEquals(2, count(CheckType.CHESTSTEALER_B));
        assertTrue(raised.stream().filter(v -> v.check == CheckType.CHESTSTEALER_B).skip(1).findFirst().get().confirmed);
    }
    @Test
    void firstClickBeforeTheAnswerIsJudgedFromTheOpen() {
        // The client handled S2D and clicked before it answered the transaction written after it (an answer that
        // arrives in a later frame, or one held back). The click can be no later than the S2D's send time plus a
        // round trip, so a click that soon after the S2D is a reaction of at most one tick.
        for (int i = 0; i < 3; i++) {
            ctx.clientBlockPlace(t, 2);
            ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
            ctx.serverOpenWindow(t, window);
            transaction();
            t += 5 * MS;
            shift(0);
            tick();
            answer();
            tick();
            close();
        }
        assertEquals(3, count(CheckType.CHESTSTEALER_A), raised.toString());
        assertTrue(raised.get(2).confirmed);
    }

    @Test
    void slowFirstClickBeforeTheAnswerPasses() {
        // A late answer (the transaction came a frame after the S2D): the hand clicked 200 ms after the open.
        for (int i = 0; i < 5; i++) {
            ctx.clientBlockPlace(t, 2);
            ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
            ctx.serverOpenWindow(t, window);
            transaction();
            for (int k = 0; k < 4; k++) {
                tick();
            }
            shift(0);
            answer();
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
    }

    /** A lost segment held the answer back: the click 130 ms after the window seems to come 65 ms after it. */
    @Test
    void aLateAnswerDoesNotMakeTheHandFaster() {
        for (int i = 0; i < 5; i++) {
            ctx.clientBlockPlace(t, 2);
            ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
            ctx.serverOpenWindow(t, window);
            transaction();
            t += 65 * MS;
            answer();
            tick();
            t += 15 * MS;
            shift(0);
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
    }

    private void shift(int slot, int item) {
        ctx.clientClickedItem(t, item);
        shift(slot);
    }

    @Test
    void doubleClickExcuseNeedsOneItem() {
        open(4);
        tick();
        // A double click on an emptied slot, then a burst of different items: a release moves one item only.
        shift(3, 4);
        shift(3, -1);
        for (int s = 10; s < 16; s++) {
            shift(s, 264 + s);
        }
        tick();
        tick();
        assertEquals(1, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void doubleClickBurstOfOneItemIsExcused() {
        open(4);
        shift(3, 4);
        tick();
        shift(3, -1);
        tick();
        // Release: every slot holding cobblestone; a full inventory returns no stack for some of them.
        for (int s = 0; s < 27; s += 3) {
            shift(s, s % 9 == 0 ? -1 : 4);
        }
        tick();
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
    }
    @Test
    void delayedStealerAtOneSlotPerTickFailsC() {
        // A stealer with a human start delay and one shift-click per tick: A and B pass, 20 new slots a second.
        for (int w = 0; w < 2; w++) {
            open(4);
            for (int s = 1; s < 27; s++) {
                shift(s, 264);
                tick();
            }
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
        assertEquals(2, count(CheckType.CHESTSTEALER_C), raised.toString());
        assertTrue(raised.stream().filter(v -> v.check == CheckType.CHESTSTEALER_C).skip(1).findFirst().get().confirmed);
    }

    @Test
    void fastHandLootingPassesC() {
        // A fast hand: a new slot about every 1.5 ticks (13 a second), butterfly repeats on the same slot free.
        for (int w = 0; w < 5; w++) {
            open(4);
            for (int s = 1; s < 27; s += 2) {
                shift(s, 264);
                shift(s, -1);
                tick();
                shift(s + 1, 264);
                tick();
                tick();
            }
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_C), raised.toString());
        assertEquals(5, checks.rateWindowsJudged());
    }

    @Test
    void dragsAndDoubleClickBurstsAreNotCountedByC() {
        open(4);
        for (int r = 0; r < 3; r++) {
            // Drag a stack over a row: one mode-5 packet per slot.
            ctx.clientWindowClick(t, window, -999, 0, 5);
            for (int s = 0; s < 9; s++) {
                ctx.clientWindowClick(t, window, 27 + s, 1, 5);
            }
            ctx.clientWindowClick(t, window, -999, 2, 5);
            tick();
        }
        // Shift double-click: the release moves every cobblestone stack at once.
        shift(3, 4);
        shift(3, -1);
        for (int s = 0; s < 27; s += 2) {
            shift(s, 4);
        }
        tick();
        assertEquals(0, count(CheckType.CHESTSTEALER_C), raised.toString());
    }
    @Test
    void doubleClickBurstThenAnotherItemInTheSameTickPasses() {
        // A butterfly spammer: the second press on slot 3 is a double click (vanilla moves every cobblestone stack on
        // its release), and the next press, still in that tick, lands on a diamond. A vanilla tick: two presses.
        for (int w = 0; w < 3; w++) {
            open(4);
            shift(3, 4);
            tick();
            shift(3, -1);
            for (int s = 9; s < 14; s++) {
                shift(s, 4);
            }
            shift(20, 264);
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
        assertEquals(0, count(CheckType.CHESTSTEALER_C), raised.toString());
    }

    @Test
    void excusedTickStillCountsOtherItems() {
        // A release of cobblestone, then four other items in that tick: those are not the release.
        open(4);
        tick();
        shift(3, 4);
        shift(3, -1);
        shift(9, 4);
        shift(10, 4);
        for (int s = 20; s < 24; s++) {
            shift(s, 260 + s);
        }
        tick();
        tick();
        assertEquals(1, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    private void pickUp(int slot, int item) {
        ctx.clientClickedItem(t, item);
        ctx.clientWindowClick(t, window, slot, 0, 0);
    }

    @Test
    void cursorShiftDoubleClickReleasePasses() {
        // The usual vanilla way to move every stack of one item (GuiContainer.mouseClicked/mouseReleased): pick up a
        // stack, then shift + double-click another one. With a stack on the cursor the presses send nothing, the
        // first release shift-clicks slot 3 once, and the second release shift-clicks every other cobblestone slot of
        // the chest in one frame. No click repeats a slot, so the old excuse (two shift-clicks on one slot) never
        // armed and the release failed B: the second chest was confirmed.
        for (int w = 0; w < 3; w++) {
            open(4);
            tick();
            pickUp(26, 4);
            tick();
            tick();
            shift(3, 4);
            tick();
            tick();
            for (int s = 4; s < 26; s += 2) {
                shift(s, 4);
            }
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
        assertEquals(0, count(CheckType.CHESTSTEALER_C), raised.toString());
    }

    @Test
    void cursorReleaseInOneFrameWithItsShiftClickPasses() {
        // A frame hitch: both releases of the double click are read in one tick, the single shift-click on slot 3
        // first, then the release on the other cobblestone slots.
        for (int w = 0; w < 3; w++) {
            open(4);
            pickUp(26, 4);
            tick();
            shift(3, 4);
            for (int s = 6; s < 24; s += 3) {
                shift(s, 4);
            }
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void releaseIntoAFullInventoryPasses() {
        // Nothing can move: the shift-click and every click of the release carry no stack.
        for (int w = 0; w < 3; w++) {
            open(4);
            pickUp(26, 4);
            tick();
            shift(3, -1);
            tick();
            for (int s = 4; s < 26; s += 3) {
                shift(s, -1);
            }
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void releaseIsTheMostCommonItemWhateverTheOrder() {
        // Two butterfly presses read before the release in a hitched frame: two other items, then five cobblestone.
        open(4);
        pickUp(26, 4);
        shift(20, 264);
        shift(21, 265);
        for (int s = 0; s < 15; s += 3) {
            shift(s, 4);
        }
        tick();
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
        close();
        open(4);
        pickUp(26, 4);
        tick();
        // A stealer that takes one item's slots and four more in a tick: the four fail, in any order.
        shift(22, 266);
        shift(1, 5);
        shift(23, 267);
        shift(4, 5);
        shift(24, 268);
        shift(7, 5);
        shift(25, 269);
        tick();
        tick();
        assertEquals(1, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void fourDifferentItemsInATickFail() {
        // No two clicks share an item, so no release: four slots fail as before.
        open(4);
        tick();
        for (int s = 0; s < 4; s++) {
            shift(s + 1, 300 + s);
        }
        tick();
        tick();
        assertEquals(1, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void fastSweepingClickerFailsCSoCIsLogOnly() {
        // A 16-17 cps clicker (butterfly or drag clicking, legit) holds shift and sweeps the mouse over a full chest:
        // every press lands on a new slot, one tick in five without one. More than 15 in a second: C cannot tell this
        // hand from a stealer at one click per tick, so it only logs until legit traces show the fastest looting.
        open(4);
        for (int s = 1; s < 27; s++) {
            if (s % 5 == 0) {
                tick();
            }
            shift(s, 4);
            tick();
        }
        close();
        assertEquals(0, count(CheckType.CHESTSTEALER_A), raised.toString());
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
        assertEquals(1, count(CheckType.CHESTSTEALER_C), raised.toString());
        assertFalse(CheckConfig.defaults().get(CheckType.CHESTSTEALER_C).alerts);
    }

    /** A refill without delay: every potion in one tick, and no double-click before it. */
    private void refill(int potions) {
        window = 0;
        ctx.clientStatus(t, ConnectionEvents.STATUS_OPEN_INVENTORY);
        for (int i = 0; i < 6; i++) {
            tick();
        }
        for (int s = 0; s < potions; s++) {
            shift(9 + 2 * s, 373);
        }
        tick();
        tick();
        ctx.clientCloseWindow(t, 0);
        tick();
    }

    @Test
    void refillInOneTickIsNoDoubleClick() {
        refill(4);
        refill(8);
        assertEquals(2, count(CheckType.CHESTSTEALER_B), raised.toString());
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void aStackOnTheCursorIsForgottenWhenTheWindowCloses() {
        open(4);
        pickUp(26, 4);
        close();
        refill(6);
        assertEquals(1, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void pressesOfAFrameThatHungPass() {
        for (int w = 0; w < 5; w++) {
            open(4);
            tick();
            // 300 ms without a frame: five presses, one every 60 ms, are read at once.
            t += 250 * MS;
            for (int s = 0; s < 5; s++) {
                shift(9 + s, 300 + s);
            }
            tick();
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
    }

    @Test
    void aDragOverTheWindowIsSpreadOverTicks() {
        // Mouse Tweaks: every slot the mouse passes, slow at the ends of the row.
        for (int w = 0; w < 5; w++) {
            open(4);
            tick();
            int slot = 9;
            for (int n : new int[] {2, 5, 2}) {
                for (int i = 0; i < n; i++, slot++) {
                    shift(slot, 300 + slot);
                }
                tick();
            }
            tick();
            close();
        }
        assertEquals(0, count(CheckType.CHESTSTEALER_B), raised.toString());
    }
}
