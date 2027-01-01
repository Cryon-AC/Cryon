package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoToolA on hand-written dig sequences (stone = 1, diamond pickaxe = 278, sword = 276), AutoToolB on hits. */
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
        ctx.addListeners(checks);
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
        // fastbreak-legit-slotswitch: the switch 0, 1, 0, 1 ticks before the click, never twice in a row at 0.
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
        for (int i = 0; i < 16; i++) {
            dig(0, PICKAXE);
        }
        assertEquals(16 - AutoToolChecks.STREAK + 1, raised.size());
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
        for (int i = 0; i < 16; i++) {
            lateDig();
        }
        assertEquals(16 - AutoToolChecks.STREAK + 1, raised.size(), raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    /**
     * A hand that presses the key and the button together: in one tick or the next, as the moment falls. The key comes
     * 30 +- 30 ms before the button, which puts 39 % in one tick (the bow of noslow-bow-switch-legit: 11 of 25).
     */
    @Test
    void handPressingKeyAndButtonTogetherPasses() {
        Random r = new Random(7);
        for (int i = 0; i < 2000; i++) {
            double key = 50 * r.nextDouble();
            int gap = (int) Math.floor((key + 30 + 30 * r.nextGaussian()) / 50);
            if (gap >= 0) {
                dig(gap, PICKAXE);
            } else if (gap == -1) {
                lateDig();
            }
        }
        assertEquals(0, raised.size(), raised.toString());
        assertTrue(checks.longestStreak() >= 4, "longest " + checks.longestStreak());
    }

    @Test
    void switchesAtTheStartAndATickLateAreTwoStreaks() {
        for (int i = 0; i < 40; i++) {
            if (i % 8 < 6) {
                dig(0, PICKAXE);
            } else {
                lateDig();
            }
        }
        assertEquals(6, checks.longestStreak());
        assertEquals(0, raised.size(), raised.toString());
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

    // ---- AutoToolB -------------------------------------------------------------------------------------------------

    private void spawnTarget() {
        ctx.serverSpawnPlayer(t, 7, 16, 64 * 32, 80);
        ctx.serverTransaction(t, 0, (short) -1, false);
        ctx.clientTransaction(t, 0, (short) -1, true);
        tick(1);
    }

    private void hit() {
        ctx.clientSwing(t);
        ctx.clientAttack(t, 7);
    }

    @Test
    void aSwitchInTheTickOfEveryHitFails() {
        spawnTarget();
        for (int i = 0; i < 20; i++) {
            // The weapon for the hit, the other item back after it.
            ctx.clientHeldItemChange(t, 2);
            hit();
            tick(1);
            ctx.clientHeldItemChange(t, 0);
            tick(9);
        }
        assertEquals(20, checks.hits());
        assertEquals(16, checks.mostSwaps());
        assertEquals(7, checks.failures(CheckType.AUTOTOOL_B));
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void aSwitchWithinTheTickAndBackFails() {
        spawnTarget();
        for (int i = 0; i < 20; i++) {
            ctx.clientHeldItemChange(t, 2);
            hit();
            ctx.clientHeldItemChange(t, 0);
            tick(10);
        }
        assertEquals(7, checks.failures(CheckType.AUTOTOOL_B));
    }

    @Test
    void aSwitchATickBeforeTheHitPasses() {
        spawnTarget();
        for (int i = 0; i < 40; i++) {
            ctx.clientHeldItemChange(t, i % 2);
            tick(1);
            hit();
            tick(9);
        }
        assertEquals(0, checks.mostSwaps());
    }

    @Test
    void aRodOrSoupBetweenTheHitsPasses() {
        spawnTarget();
        for (int i = 0; i < 40; i++) {
            // Rod out, cast, back to the sword and hit in the same tick.
            ctx.clientHeldItemChange(t, 1);
            ctx.clientBlockPlace(t, 255);
            tick(4);
            ctx.clientHeldItemChange(t, 0);
            hit();
            tick(5);
        }
        assertEquals(0, checks.mostSwaps());
        assertEquals(0, raised.size(), raised.toString());
    }

    @Test
    void playingWithTheWheelWhileClickingPasses() {
        spawnTarget();
        Random r = new Random(5);
        int slot = 0;
        for (int i = 0; i < 20 * 60 * 30; i++) {
            // 7 notches and 10 clicks a second for half an hour.
            if (r.nextInt(20) < 7) {
                slot = (slot + (r.nextBoolean() ? 1 : 8)) % 9;
                ctx.clientHeldItemChange(t, slot);
            }
            if (r.nextInt(2) == 0) {
                hit();
            }
            tick(1);
        }
        assertEquals(0, checks.violations(CheckType.AUTOTOOL_B), "most " + checks.mostSwaps());
    }
}
