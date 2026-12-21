package com.rajozost.anticheat.core.check.cheststealer;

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
        ctx.addWindowListener(checks);
        ctx.addTransactionListener(checks);
        ctx.addTickListener(checks);
        ctx.addPlaceListener(checks);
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
        for (int s = 0; s < 4; s++) {
            shift(s + 5);
        }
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

    private void shift(int slot, int item) {
        ctx.clientClickedItem(t, item);
        shift(slot);
    }

    @Test
    void doubleClickExcuseNeedsOneItem() {
        open(4);
        // A second shift-click on an emptied slot arms the excuse for nothing; the burst then moves different items.
        shift(3, 4);
        shift(3, -1);
        for (int s = 10; s < 16; s++) {
            shift(s, 264 + s);
        }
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
}
