package com.rajozost.anticheat.core.check.tower;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TowerA on a simulated 1.8.9 player towering with real jump arcs, and on tower cheats. */
class TowerChecksTest {

    private static final long MS = 1_000_000L;
    private static final int GROUND = 64;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final TowerChecks checks = new TowerChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private double y = GROUND;
    /** Level of the highest block of the tower (its top is at level + 1); the ground block is GROUND - 1. */
    private int top = GROUND - 1;

    TowerChecksTest() {
        ctx.addPlaceListener(checks);
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0, 1);
        flying(true);
    }

    private void flying(boolean ground) {
        ctx.clientFlying(t, true, 0.5, y, 0.5, true, 0F, 90F, ground);
        t += 50 * MS;
    }

    /** Clicks the top of the highest block if the feet (last sent) are above the new block. */
    private boolean place() {
        if (y < top + 2 - 1e-9) {
            return false;
        }
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, 0, top, 0, 8, 16, 8);
        top++;
        return true;
    }

    /** One vanilla jump from the tower top, placing at the earliest ({@code late} false) or latest possible click. */
    private void legitJump(boolean late) {
        double base = top + 1;
        double motion = (double) 0.42F;
        boolean placed = false;
        for (int i = 0; i < 20; i++) {
            if (!placed && (!late || y + (motion - 0.08) * 0.98 < base + 1 - 1e-9 && y > base + 1 - 1e-9)) {
                placed = place();
            }
            double next = y + motion;
            motion = (motion - 0.08D) * 0.98D;
            if (next <= top + 1) {
                y = top + 1;
                flying(true);
                return;
            }
            y = next;
            flying(false);
        }
    }

    @Test
    void vanillaTowerPasses() {
        for (int i = 0; i < 30; i++) {
            legitJump(i % 3 == 1);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.placementsJudged() >= 25, "judged " + checks.placementsJudged());
        assertEquals(GROUND - 1 + 30, top);
    }

    @Test
    void fastTowerFails() {
        // A tower module: places as soon as the feet clear a block and jumps again in the air (0.42 each block).
        for (int i = 0; i < 20; i++) {
            double motion = (double) 0.42F;
            for (int k = 0; k < 3; k++) {
                y += motion;
                motion = (motion - 0.08D) * 0.98D;
                flying(false);
            }
            place();
        }
        assertTrue(raised.size() >= 15, raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void knockbackUpIsNotJudged() {
        ctx.serverEntityVelocity(t, 1, 0, 8000, 0);
        for (int i = 0; i < 6; i++) {
            y += 0.5;
            flying(false);
            place();
        }
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void stackingWhileJumpingOffAHigherStepPasses() {
        // Bridging up a staircase: each jump starts from a step one block above the top of this column, clicks the
        // column's top on the 2nd air tick and the new block's top on the 3rd (mc-test 2026-11-29).
        for (int i = 0; i < 10; i++) {
            double base = top + 2;
            y = base;
            flying(true);
            y = base + 0.41999998688697815;
            flying(false);
            y = base + 0.7531999805212024;
            flying(false);
            assertTrue(place());
            y = base + 1.0013359791121417;
            flying(false);
            assertTrue(place());
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.placementsJudged() >= 10, "judged " + checks.placementsJudged());
    }

    @Test
    void towerHighAboveItsBlocksFails() {
        // A tower module that keeps the feet a block above the column and rises 0.42 every tick.
        y = top + 2.9;
        flying(false);
        for (int i = 0; i < 60; i++) {
            y += 0.42;
            flying(false);
            place();
        }
        assertTrue(raised.size() >= 10, raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }
}
