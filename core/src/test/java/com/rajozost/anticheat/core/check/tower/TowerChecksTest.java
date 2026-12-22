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
            // The rest of the arc onto the column, and a jump from it onto the next step (no rise faster than a
            // jump between two steps).
            for (double h : new double[]{1.1661, 1.2492, 1.2522, 1.1767, 1.0247}) {
                y = base + h;
                flying(false);
            }
            y = base + 1;
            flying(true);
            for (double h : new double[]{0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522, 1.1767, 1.0247}) {
                y = base + 1 + h;
                flying(false);
            }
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

    /** Clicks the top of the block at level {@code level} in column {@code x} (z 0); the feet must be above it. */
    private void placeAt(int x, int level) {
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, x, level, 0, 8, 16, 8);
    }

    @Test
    void towerTwoColumnsWideFails() {
        // A tower module that straddles two columns and builds them one after the other (a level every second
        // click), so no column gets two blocks in a row: every block still rises the player one level.
        y = top + 2;
        ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, false);
        t += 50 * MS;
        int level = top;
        for (int i = 0; i < 30; i++) {
            placeAt(0, level);
            ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, false);
            t += 50 * MS;
            placeAt(1, level);
            level++;
            y = level + 2;
            ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, false);
            t += 50 * MS;
        }
        assertTrue(raised.size() >= 10, raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void vanillaTowerTwoColumnsWidePasses() {
        // The same two columns by hand: one jump per level, both blocks of a level in it.
        ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, true);
        t += 50 * MS;
        for (int i = 0; i < 20; i++) {
            double base = top + 1;
            double motion = (double) 0.42F;
            int placed = 0;
            for (int k = 0; k < 20; k++) {
                if (placed < 2 && y >= top + 2 - 1e-9) {
                    placeAt(placed, top);
                    placed++;
                    if (placed == 2) {
                        top++;
                    }
                }
                double next = y + motion;
                motion = (motion - 0.08D) * 0.98D;
                if (placed == 2 && next <= top + 1) {
                    y = top + 1;
                    ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, true);
                    t += 50 * MS;
                    break;
                }
                y = next;
                ctx.clientFlying(t, true, 1.0, y, 0.5, true, 0F, 90F, false);
                t += 50 * MS;
            }
            assertEquals(base, top, 1e-9);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.placementsJudged() >= 15, "judged " + checks.placementsJudged());
    }

    @Test
    void clipTowerFails() {
        // A tower module that moves the feet straight up onto the next level after every block (a rise of a block in
        // one tick, as a slime bounce gives once).
        y = top + 2;
        flying(false);
        for (int i = 0; i < 30; i++) {
            assertTrue(place());
            y = top + 2;
            flying(false);
            flying(false);
        }
        assertTrue(raised.size() >= 10, raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void slimeThrowRestartsTheRun() {
        // A bounce off a slime block: a throw that rises a block in its first tick; blocks placed under the player on
        // the way up are not judged.
        y = top + 1;
        flying(true);
        double motion = 1.2;
        for (int k = 0; k < 12 && motion > 0; k++) {
            y += motion;
            motion = (motion - 0.08D) * 0.98D;
            flying(false);
            place();
        }
        assertTrue(raised.isEmpty(), raised.toString());
    }

    // ---- 1.9+ clients that skip idle ticks ----------------------------------------------------------------------

    /** One vanilla 1.9+ jump (cutoff 0.003) whose flying packets are left out while the feet moved under 0.03. */
    private void skippingJump(boolean late) {
        double base = top + 1;
        double motion = (double) 0.42F;
        double sent = y;
        boolean placed = false;
        for (int i = 0; i < 20; i++) {
            if (!placed && (!late || y + (motion - 0.08) * 0.98 < base + 1 - 1e-9 && sent > base + 1 - 1e-9)) {
                double real = y;
                y = sent;
                placed = place();
                y = real;
            }
            double next = y + motion;
            motion = (motion - 0.08D) * 0.98D;
            if (Math.abs(motion) < 0.003D) {
                motion = 0;
            }
            if (next <= top + 1) {
                y = top + 1;
                sent = y;
                flying(true);
                return;
            }
            y = next;
            if (Math.abs(y - sent) > 0.03D) {
                sent = y;
                flying(false);
            } else {
                t += 50 * MS;
            }
        }
    }

    @Test
    void skippingClientVanillaTowerPasses() {
        ctx.clientVersion(t, 107);
        for (int i = 0; i < 30; i++) {
            skippingJump(i % 3 == 1);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.placementsJudged() >= 25, "judged " + checks.placementsJudged());
    }

    @Test
    void skippingClientFastTowerFails() {
        ctx.clientVersion(t, 107);
        // A steady second of flying packets: before it no packet shows how late the others came.
        for (int i = 0; i < 20; i++) {
            flying(true);
        }
        for (int i = 0; i < 20; i++) {
            flying(true); // named after its first packet: no span is proven one tick before a second of them
        }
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
    }
}
