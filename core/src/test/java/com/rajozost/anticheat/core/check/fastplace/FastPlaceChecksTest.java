package com.rajozost.anticheat.core.check.fastplace;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.HumanClicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastPlaceChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final FastPlaceChecks checks = new FastPlaceChecks(CheckConfig::defaults, violations::add);
    private long t;
    private int y = 64;

    FastPlaceChecksTest() {
        player.addListeners(checks);
    }

    /** One rightClickMouse() on air (or a block click that did nothing) with an item of {@code kind} in hand. */
    private void use(int kind) {
        player.traceItemUse(t, kind);
        player.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void tick() {
        t += 50 * MS;
        player.clientFlying(t, true, 0.5, 65, 0.5, true, 0, 80, true);
    }

    /** One rightClickMouse() on the block under the crosshair, as the platform reports it. */
    private void click(int x, int by, int z, int face, int cx, int cy, int cz) {
        player.clientBlockPlace(t, face);
        player.placeTarget(t, x, by, z, cx, cy, cz);
        player.clientSwing(t);
    }

    private void place() {
        click(0, y++, 0, 1, 8, 16, 8);
    }

    private long count(CheckType type) {
        return violations.stream().filter(v -> v.check == type).count();
    }

    @Test
    void heldButtonEveryFourTicksPasses() {
        for (int i = 0; i < 400; i++) {
            if (i % 4 == 0) {
                place();
            }
            tick();
        }
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void humanClickingPasses() {
        // Jitter at 10-16 cps: clicks at random times, quantised to the tick they fall in.
        Random random = new Random(7);
        double next = 0;
        for (int tickIndex = 0; tickIndex < 4000; tickIndex++) {
            double end = (tickIndex + 1) * 50.0;
            while (next < end) {
                // One pick per tick: every click of the tick hits the same block.
                click(0, 64 + tickIndex, 0, 1, 8, 16, 8);
                next += 1000.0 / (10 + random.nextInt(7)) + random.nextGaussian() * 15.0;
            }
            tick();
        }
        assertEquals(0, count(CheckType.FASTPLACE_A), violations.toString());
        assertEquals(0, count(CheckType.FASTPLACE_B), violations.toString());
    }

    @Test
    void placingEveryTickFails() {
        for (int i = 0; i < 40; i++) {
            place();
            tick();
        }
        assertTrue(checks.failures(CheckType.FASTPLACE_A) > 0);
        assertTrue(checks.violations(CheckType.FASTPLACE_A) > 0);
        assertEquals(39, checks.longestRun());
    }

    @Test
    void shortRunsEveryTickPass() {
        for (int r = 0; r < 50; r++) {
            for (int i = 0; i < FastPlaceChecks.STREAK; i++) {
                place();
                tick();
            }
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
    }

    @Test
    void bridgingEveryTickWithAirUnderTheCrosshairFails() {
        // FastPlace delay 0 while bridging: every 3rd tick the pick is air, so the client sends a face-255 C08.
        for (int i = 0; i < 40; i++) {
            if (i % 3 == 2) {
                use(ConnectionEvents.USE_NONE);
            } else {
                place();
            }
            tick();
        }
        assertTrue(checks.violations(CheckType.FASTPLACE_A) > 0, violations.toString());
        assertEquals(39, checks.longestRun(1));
    }

    @Test
    void failedBlockClickWithItsItemUseCountsOnce() {
        // A block click that did nothing is followed by a face-255 C08 of the same rightClickMouse().
        for (int i = 0; i < 40; i++) {
            place();
            use(ConnectionEvents.USE_NONE);
            tick();
        }
        assertTrue(checks.violations(CheckType.FASTPLACE_A) > 0, violations.toString());
        assertEquals(39, checks.longestRun(1));
    }

    @Test
    void secondPressInATickEndsTheRun() {
        for (int i = 0; i < 400; i++) {
            place();
            if (i % 6 == 5) {
                use(ConnectionEvents.USE_NONE);
                place();
            }
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A), violations.toString());
    }

    @Test
    void swordBlockingEveryTickIsNotFastPlace() {
        for (int i = 0; i < 200; i++) {
            use(ConnectionEvents.USE_BLOCK);
            tick();
        }
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void heldEveryTwoTicksFailsC() {
        for (int i = 0; i < 120; i++) {
            if (i % 2 == 0) {
                place();
            }
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
        assertTrue(checks.violations(CheckType.FASTPLACE_C) > 0, violations.toString());
        assertEquals(59 - FastPlaceChecks.STREAK_2 + 1, checks.failures(CheckType.FASTPLACE_C));
    }

    @Test
    void heldEveryThreeTicksFailsC() {
        for (int i = 0; i < 120; i++) {
            if (i % 3 == 0) {
                place();
            }
            tick();
        }
        assertTrue(checks.violations(CheckType.FASTPLACE_C) > 0, violations.toString());
    }

    @Test
    void shortRunsOfTwoAndThreeTicksPass() {
        for (int r = 0; r < 40; r++) {
            int gap = 2 + r % 2;
            int streak = gap == 2 ? FastPlaceChecks.STREAK_2 : FastPlaceChecks.STREAK_3;
            for (int i = 0; i < streak; i++) {
                place();
                for (int k = 0; k < gap; k++) {
                    tick();
                }
            }
            tick();
            tick();
            tick();
            tick();
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_C), violations.toString());
    }

    @Test
    void steadyHumanClickingPassesC() {
        // Right-click spam at 6-11 cps (6.67 and 10 = exactly 3 and 2 ticks) with 25 ms human jitter per press.
        for (double cps : new double[] {6, 20.0 / 3.0, 7, 8, 9, 9.5, 10, 10.5, 11}) {
            Random random = new Random((long) (cps * 100));
            double next = 0;
            for (int tickIndex = 0; tickIndex < 4000; tickIndex++) {
                double end = (tickIndex + 1) * 50.0;
                while (next < end) {
                    click(0, 64 + tickIndex, 0, 1, 8, 16, 8);
                    next += 1000.0 / cps + random.nextGaussian() * 25.0;
                }
                tick();
            }
            tick();
            tick();
            tick();
            tick();
            tick();
        }
        assertEquals(0, count(CheckType.FASTPLACE_C), violations.toString());
    }

    /** The corpus hands nearest to 10 CPS, here on the right button: 20 sessions of 5 minutes each. */
    @Test
    void handsOfTheCorpusPassC() {
        for (HumanClicks.Skill skill : HumanClicks.CORPUS) {
            if (skill.meanMs < 100.0D || skill.meanMs > 105.0D) {
                continue;
            }
            for (int seed = 0; seed < 20; seed++) {
                FastPlaceChecksTest session = new FastPlaceChecksTest();
                HumanClicks hand = new HumanClicks(skill, new Random(seed));
                double next = 0.0D;
                for (int i = 0; i < 6000; i++) {
                    for (; next < (i + 1) * 50.0D; next += hand.interval()) {
                        session.click(0, i, 0, 1, 8, 16, 8);
                    }
                    session.tick();
                }
                assertEquals(0, session.count(CheckType.FASTPLACE_C), skill + " seed " + seed);
            }
        }
    }

    @Test
    void doubleClickOnSameTargetPasses() {
        for (int i = 0; i < 100; i++) {
            click(3, 63, 4, 1, 5, 16, 9);
            click(3, 63, 4, 1, 5, 16, 9);
            tick();
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_B));
        assertEquals(100, checks.sameTickClicks());
    }

    @Test
    void twoTargetsInOneTickFail() {
        for (int i = 0; i < 5; i++) {
            click(0, 63, i, 1, 8, 16, 8);
            click(0, 63, i + 1, 1, 8, 16, 8);
            tick();
            tick();
            tick();
        }
        assertEquals(5, checks.failures(CheckType.FASTPLACE_B));
        assertTrue(checks.violations(CheckType.FASTPLACE_B) > 0);
    }

    @Test
    void otherFaceOrCursorInOneTickFails() {
        click(0, 63, 0, 1, 8, 16, 8);
        click(0, 63, 0, 2, 8, 16, 8);
        tick();
        click(0, 63, 0, 1, 8, 16, 8);
        click(0, 63, 0, 1, 9, 16, 8);
        tick();
        assertEquals(2, checks.failures(CheckType.FASTPLACE_B));
    }

    @Test
    void useItemClicksAreIgnored() {
        for (int i = 0; i < 100; i++) {
            player.clientBlockPlace(t, 255);
            tick();
        }
        assertEquals(0, checks.judged());
        assertTrue(violations.isEmpty());
    }

    @Test
    void noPrematureCadenceFailureOnMultiPressThresholdTick() {
        // The last tick of each run has a second press: the qualifying single-click cadence never reaches STREAK.
        for (int r = 0; r < 8; r++) {
            for (int i = 0; i < FastPlaceChecks.STREAK; i++) {
                place();
                tick();
            }
            click(0, 64, 0, 1, 8, 16, 8);
            click(0, 64, 0, 1, 8, 16, 8);
            tick();
            for (int i = 0; i < 4; i++) {
                tick();
            }
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
        assertEquals(0, checks.violations(CheckType.FASTPLACE_A));
    }

    @Test
    void noPrematureSlowCadenceFailureOnMultiPressThresholdTick() {
        for (int gap : new int[] {2, 3}) {
            int streak = gap == 2 ? FastPlaceChecks.STREAK_2 : FastPlaceChecks.STREAK_3;
            for (int r = 0; r < 4; r++) {
                for (int i = 0; i < streak; i++) {
                    place();
                    for (int k = 0; k < gap; k++) {
                        tick();
                    }
                }
                click(0, 64, 0, 1, 8, 16, 8);
                click(0, 64, 0, 1, 8, 16, 8);
                tick();
                for (int k = 0; k < 4; k++) {
                    tick();
                }
            }
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_C));
        assertEquals(0, checks.violations(CheckType.FASTPLACE_C));
    }

    @Test
    void singlePressThresholdTickStillFailsWhenItEnds() {
        for (int i = 0; i < FastPlaceChecks.STREAK; i++) {
            place();
            tick();
        }
        place();
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
        tick();
        assertEquals(1, checks.failures(CheckType.FASTPLACE_A));
    }

    @Test
    void nonPlacingUseOnThresholdTickInvalidatesCadence() {
        for (int r = 0; r < 8; r++) {
            for (int i = 0; i < FastPlaceChecks.STREAK; i++) {
                place();
                tick();
            }
            place();
            use(ConnectionEvents.USE_BLOCK);
            tick();
            for (int i = 0; i < 4; i++) {
                tick();
            }
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
    }

    @Test
    void cameraSpanAtThresholdIsNotCadenceEvidence() {
        player.serverJoinGame(t, 1);
        for (int i = 0; i < FastPlaceChecks.STREAK; i++) {
            place();
            tick();
        }
        player.serverCamera(t, 7);
        place();
        t += 200 * MS;
        player.serverCamera(t, 1);
        player.serverTransaction(t, 0, (short) -1, false);
        player.clientTransaction(t, 0, (short) -1, true);
        tick();
        assertEquals(0, checks.failures(CheckType.FASTPLACE_A));
    }

    // ---- 1.9+ clients that skip idle ticks ----------------------------------------------------------------------

    /** A 1.9 client (no tick end) with a steady second of flying packets behind it. */
    private void skippingClient() {
        player.clientVersion(t, 107);
        for (int i = 0; i < 40; i++) {
            tick();
        }
    }

    @Test
    void skippingClientTwoTargetsInOneTickFail() {
        skippingClient();
        for (int i = 0; i < 5; i++) {
            click(0, 63, i, 1, 8, 16, 8);
            click(0, 63, i + 1, 1, 8, 16, 8);
            tick();
            tick();
            tick();
        }
        assertEquals(5, checks.failures(CheckType.FASTPLACE_B));
    }

    @Test
    void skippingClientTargetsOfSeveralTicksInOneSpanPass() {
        skippingClient();
        for (int i = 0; i < 20; i++) {
            // A held button standing still: a click, three idle ticks without a flying packet, the next click.
            click(0, 64 + 2 * i, 0, 1, 8, 16, 8);
            t += 150 * MS;
            click(0, 65 + 2 * i, 0, 1, 8, 16, 8);
            tick();
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTPLACE_B), violations.toString());
        assertEquals(20, checks.sameTickClicks());
    }

    @Test
    void skippingClientHeldButtonWithIdleTicksPasses() {
        skippingClient();
        // Clicks every 4th tick, a flying packet only every other tick: two flying packets per click.
        for (int i = 0; i < 400; i++) {
            if (i % 4 == 0) {
                place();
            }
            if (i % 2 == 0) {
                t += 50 * MS;
            } else {
                tick();
            }
        }
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void skippingClientPlacingEveryTickFails() {
        skippingClient();
        for (int i = 0; i < 40; i++) {
            place();
            tick();
        }
        assertTrue(checks.violations(CheckType.FASTPLACE_A) > 0, violations.toString());
    }
}
