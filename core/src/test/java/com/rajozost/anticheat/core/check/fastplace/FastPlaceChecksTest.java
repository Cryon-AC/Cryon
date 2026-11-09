package com.rajozost.anticheat.core.check.fastplace;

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

class FastPlaceChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final FastPlaceChecks checks = new FastPlaceChecks(CheckConfig::defaults, violations::add);
    private long t;
    private int y = 64;

    FastPlaceChecksTest() {
        player.addPlaceListener(checks);
        player.addTickListener(checks);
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
    void cadenceOfTwoTicksIsNotJudged() {
        for (int i = 0; i < 200; i++) {
            if (i % 2 == 0) {
                place();
            }
            tick();
        }
        assertTrue(violations.isEmpty(), violations.toString());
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
}
