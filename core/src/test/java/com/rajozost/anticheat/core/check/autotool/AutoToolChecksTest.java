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
        ctx.addFlagListener(checks);
        ctx.addDigListener(checks);
        ctx.addPlaceListener(checks);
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
    void aSwitchInTheTickOfFastHitsFails() {
        spawnTarget();
        for (int i = 0; i < 20; i++) {
            // Eight hits a second, the weapon for each and the other item back after it.
            ctx.clientHeldItemChange(t, 2);
            hit();
            tick(1);
            ctx.clientHeldItemChange(t, 0);
            tick(i % 2 == 0 ? 1 : 2);
        }
        assertEquals(20, checks.hits());
        assertEquals(16, checks.mostSwaps());
        assertTrue(checks.failures(CheckType.AUTOTOOL_B) >= 4, "failed " + checks.failures(CheckType.AUTOTOOL_B));
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void aSwitchWithinTheTickAndBackFails() {
        spawnTarget();
        for (int i = 0; i < 20; i++) {
            ctx.clientHeldItemChange(t, 2);
            hit();
            ctx.clientHeldItemChange(t, 0);
            tick(2);
        }
        assertEquals(4, checks.failures(CheckType.AUTOTOOL_B));
    }

    @Test
    void aSwapMacroOnTimedHitsFails() {
        spawnTarget();
        Random r = new Random(3);
        for (int i = 0; i < AutoToolChecks.STEADY_HITS + 5; i++) {
            // A hand's own timed hits; the macro switches with the click and back two ticks after it.
            ctx.clientHeldItemChange(t, 2);
            hit();
            tick(2);
            ctx.clientHeldItemChange(t, 0);
            tick(9 + r.nextInt(4));
        }
        assertEquals(6, checks.failures(CheckType.AUTOTOOL_B));
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    /**
     * Attribute swapping by hand at every timed hit, for four hours of fights: the key goes down up to 60 ms before the
     * click or with it, and the sword's key {@code gap} ms after it. The client reads both at its next tick; a key
     * without a click in its tick sends its {@code C09} at the start of the next one.
     */
    @Test
    void swappingByHandAtEveryHitPasses() {
        for (double gap : new double[]{45.0D, 60.0D, 75.0D, 100.0D}) {
            for (double spread : new double[]{6.0D, 10.0D, 20.0D}) {
                new AutoToolChecksTest().swapByHand(gap, spread);
            }
        }
    }

    private void swapByHand(double gap, double spread) {
        spawnTarget();
        Random r = new Random((long) (gap * 100.0D + spread));
        double ms = 0.0D;
        long at = 0;
        for (int i = 0; i < 20_000; i++) {
            double click = ms + 625.0D + r.nextGaussian() * 30.0D;
            double key = click - 25.0D + r.nextGaussian() * 12.0D;
            double back = Math.max(click, key) + gap + r.nextGaussian() * spread;
            long hitTick = (long) Math.floor(click / 50.0D);
            long keyTick = (long) Math.floor(key / 50.0D);
            long sent = keyTick == hitTick ? hitTick : keyTick + 1;
            long backSent = Math.max(Math.max(sent, hitTick), (long) Math.floor(back / 50.0D)) + 1;
            for (; at < backSent; at++) {
                if (at == sent && sent <= hitTick) {
                    ctx.clientHeldItemChange(t, 2);
                }
                if (at == hitTick) {
                    hit();
                }
                if (at == sent && sent > hitTick) {
                    ctx.clientHeldItemChange(t, 2);
                }
                tick(1);
            }
            ctx.clientHeldItemChange(t, 0);
            ms = click;
        }
        assertTrue(checks.mostSwaps() >= 14, "swaps " + checks.mostSwaps());
        assertEquals(0, checks.failures(CheckType.AUTOTOOL_B), "gap " + gap + " spread " + spread + ": most "
                + checks.mostSteady());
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
