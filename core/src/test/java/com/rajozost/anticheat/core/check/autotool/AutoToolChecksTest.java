package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoToolA on hand-written dig sequences (stone = 1, diamond pickaxe = 278, sword = 276). */
class AutoToolChecksTest {

    private static final long MS = 1_000_000L;
    private static final int STONE = 1;
    private static final int PICKAXE = 278;
    private static final int SWORD = 276;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoToolChecks checks = new AutoToolChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private int x;

    AutoToolChecksTest() {
        ctx.addFlagListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.clientHeldItemChange(t, 0);
        tick(30);
    }

    private void tick(int n) {
        for (int i = 0; i < n; i++) {
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
            t += 50 * MS;
        }
    }

    /** Switches to slot 1 (pickaxe) {@code before} ticks before a fresh START, digs, breaks, switches back to 0. */
    private void dig(int before, int item) {
        ctx.clientHeldItemChange(t, 1);
        tick(before);
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, 64, 0, STONE, item, 0);
        tick(8);
        ctx.clientDigging(t, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(t, x++, 64, 0, STONE, item, 0);
        tick(3);
        ctx.clientHeldItemChange(t, 0);
        tick(10);
    }

    @Test
    void humanSwitchesBeforeTheClick() {
        // The owner's fastbreak-legit-slotswitch: the switch 0, 1, 0, 1 ticks before the click, never twice in a row at 0.
        int[] gaps = {0, 1, 0, 1, 0, 2, 0, 1, 3, 0, 1, 0, 2, 0, 1};
        for (int g : gaps) {
            dig(g, PICKAXE);
        }
        assertEquals(0, raised.size());
        assertEquals(gaps.length, checks.judged());
        assertEquals(1, checks.longestStreak());
    }

    @Test
    void autoToolEveryDigFails() {
        for (int i = 0; i < 8; i++) {
            dig(0, PICKAXE);
        }
        assertEquals(7, raised.size());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void switchingToANonToolDoesNotCount() {
        for (int i = 0; i < 8; i++) {
            dig(0, SWORD);
        }
        assertEquals(0, raised.size());
    }

    @Test
    void switchWhileDiggingAbortsAndIsNotAFreshStart() {
        for (int i = 0; i < 8; i++) {
            ctx.clientDigging(t, ConnectionEvents.DIG_START);
            ctx.digTarget(t, x, 64, 0, STONE, SWORD, 0);
            tick(3);
            ctx.clientHeldItemChange(t, 1);
            ctx.clientDigging(t, ConnectionEvents.DIG_ABORT);
            ctx.clientDigging(t, ConnectionEvents.DIG_START);
            ctx.digTarget(t, x, 64, 0, STONE, PICKAXE, 0);
            tick(8);
            ctx.clientDigging(t, ConnectionEvents.DIG_FINISH);
            ctx.digTarget(t, x++, 64, 0, STONE, PICKAXE, 0);
            ctx.clientHeldItemChange(t, 0);
            tick(10);
        }
        assertEquals(0, raised.size());
    }
    @Test
    void switchRecencyIncludesBoundaryButNotOlderSwitches() {
        dig(AutoToolChecks.RECENT_TICKS, PICKAXE);
        assertEquals(1, checks.judged());
        dig(AutoToolChecks.RECENT_TICKS + 1, PICKAXE);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void earlierToolSelectionResetsStreak() {
        dig(0, PICKAXE);
        dig(1, PICKAXE);
        dig(0, PICKAXE);
        assertEquals(3, checks.judged());
        assertEquals(1, checks.longestStreak());
        assertEquals(0, checks.failures());
    }

    /** A module that switches on the dig: START with slot 0, next tick C09 to the pickaxe, ABORT and START again. */
    private void lateDig() {
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, 64, 0, STONE, 0, 0);
        tick(1);
        ctx.clientHeldItemChange(t, 1);
        ctx.clientDigging(t, ConnectionEvents.DIG_ABORT);
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, 64, 0, STONE, PICKAXE, 0);
        tick(8);
        ctx.clientDigging(t, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(t, x++, 64, 0, STONE, PICKAXE, 0);
        tick(3);
        ctx.clientHeldItemChange(t, 0);
        tick(10);
    }

    @Test
    void autoToolOneTickLateFails() {
        for (int i = 0; i < 8; i++) {
            lateDig();
        }
        assertEquals(7, raised.size(), raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void handNoticingTheWrongToolLaterPasses() {
        // Clicks with the sword out, sees it, switches 3-6 ticks later (restart), then the next dig with the tool ready.
        for (int i = 0; i < 8; i++) {
            ctx.clientDigging(t, ConnectionEvents.DIG_START);
            ctx.digTarget(t, x, 64, 0, STONE, SWORD, 0);
            tick(3 + i % 4);
            ctx.clientHeldItemChange(t, 1);
            ctx.clientDigging(t, ConnectionEvents.DIG_ABORT);
            ctx.clientDigging(t, ConnectionEvents.DIG_START);
            ctx.digTarget(t, x, 64, 0, STONE, PICKAXE, 0);
            tick(8);
            ctx.clientDigging(t, ConnectionEvents.DIG_FINISH);
            ctx.digTarget(t, x++, 64, 0, STONE, PICKAXE, 0);
            tick(3);
            ctx.clientHeldItemChange(t, 0);
            tick(10);
        }
        assertEquals(0, raised.size(), raised.toString());
    }
}
