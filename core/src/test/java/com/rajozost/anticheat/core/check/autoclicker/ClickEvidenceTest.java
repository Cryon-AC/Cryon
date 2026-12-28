package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What counts as evidence of a clicker, and for how long. */
class ClickEvidenceTest {

    private static final long TICK = 50_000_000L;
    private static final int DIAMOND_SWORD = 276;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private int clicks;

    ClickEvidenceTest() {
        ctx.addTickListener(checks);
        ctx.addTickListener((p, n) -> clicks += p.clicks().leftClicksThisTick());
    }

    private void tick(int swings) {
        for (int k = 0; k < swings; k++) {
            ctx.clientSwing(nanos);
        }
        nanos += TICK;
        ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
    }

    private void idle(int ticks) {
        for (int k = 0; k < ticks; k++) {
            tick(0);
        }
    }

    /** Right click held down with {@code item} in the hand, which swings with every use: one every 4 ticks. */
    private void useHeldDown(int item, int uses) {
        for (int k = 0; k < uses; k++) {
            ctx.traceUsedItem(nanos, item, 0);
            ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
            tick(1);
            idle(3);
        }
    }

    @Test
    void rodHeldDownIsNoClicker() {
        useHeldDown(ConnectionEvents.ITEM_FISHING_ROD, 400);
        assertEquals(0, clicks);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_G));
        // The next swing in the tick, and an attack, are clicks.
        ctx.traceUsedItem(nanos, ConnectionEvents.ITEM_FISHING_ROD, 0);
        ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick(2);
        assertEquals(1, clicks);
    }

    @Test
    void rodOfA17ClientIsNoClicker() {
        ctx.clientVersion(0, Protocols.V1_7_6);
        useHeldDown(ConnectionEvents.ITEM_FISHING_ROD, 400);
        assertEquals(0, clicks);
    }

    @Test
    void swingAfterAnotherItemIsAClick() {
        useHeldDown(DIAMOND_SWORD, 400);
        assertEquals(400, clicks);
        assertTrue(checks.failures(CheckType.AUTOCLICKER_G) > 0);
    }

    @Test
    void twoDragsWithAPauseAreNotOneRun() {
        // Two drags of 130 clicks, one or two in every tick, 4 s apart: four judgements each, one short of a failure.
        for (int drag = 0; drag < 2; drag++) {
            for (int k = 0; k < 87; k++) {
                tick(1 + k % 2);
            }
            idle(80);
        }
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void doubleClickStartsNoHeldRun() {
        // Two fingers that hit one tick, then ten ticks with a click: nine gaps of a tick between single clicks.
        for (int k = 0; k < 6; k++) {
            tick(2);
            for (int i = 0; i < 10; i++) {
                tick(1);
            }
            idle(6);
        }
        assertEquals(9, checks.held.longest);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void heldRunCountsAgainEveryTwentyTicks() {
        for (int k = 0; k < 60; k++) {
            tick(1);
        }
        assertEquals(2, checks.failures(CheckType.AUTOCLICKER_I), "at 10, 30 and 50 gaps; the first only counts");
    }

    /** Three times a gap of {@code gapMs}, then 14 ticks with one click each, {@code tickMs} apart. */
    private void clicksAfterGaps(int gapMs, int tickMs) {
        for (int k = 0; k < 3; k++) {
            idle(60);
            nanos += gapMs * 1_000_000L - TICK;
            tick(0);
            for (int i = 0; i < 14; i++) {
                nanos += tickMs * 1_000_000L - TICK;
                tick(1);
            }
        }
    }

    @Test
    void ticksOfASlowTimerAreNoHeldRun() {
        // Up to 1.12.1 a second without a frame slows the game's timer for some seconds: a hand at 17.5 clicks a second
        // then clicks once in every tick.
        clicksAfterGaps(1_500, 57);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void heldRunAfterAShortFreezeCounts() {
        clicksAfterGaps(700, 50);
        assertEquals(2, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void regularWindowsOfTwoFightsAreNotOneFight() {
        SubCheck rule = new SubCheck(CheckType.AUTOCLICKER_B, CheckConfig::defaults, v -> { });
        JudgedRun run = new JudgedRun(rule, 10);
        for (int k = 0; k < 4; k++) {
            run.add(true, true);
        }
        run.onBreak();
        run.add(true, true);
        assertFalse(run.fails(5.0D), "one regular window in this fight");
        for (int k = 0; k < 4; k++) {
            run.add(true, true);
        }
        assertTrue(run.fails(5.0D));
    }

    @Test
    void unevenHandAfterAFreezeKeepsItsRate() {
        // A hand at 12 clicks a second; the game freezes for 0.9 s and the next tick gets all of its clicks.
        Random r = new Random(5);
        for (int k = 0; k < 40; k++) {
            for (int i = 0; i < 60; i++) {
                tick(r.nextDouble() < 0.6D ? 1 : 0);
            }
            nanos += 17 * TICK;
            tick(11);
        }
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_C));
    }
}
