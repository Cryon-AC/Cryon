package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A 26.3 viewer's queue of steps ({@link StepRows}, docs/CLIENT-1.9.md "Other entities"). */
class StepRowsTest {

    private static TrackedPlayer entity(int mobType) {
        TrackedPlayer p = new TrackedPlayer(1, mobType, 0, 64 * 32, 0, 0);
        p.setVersion(Protocols.V26_3);
        return p;
    }

    /** How far the nearest branch's ball is from ({@code x}, {@code y}, {@code z}); 0 inside one. */
    private static double outside(TrackedPlayer p, double x, double y, double z) {
        double best = Double.POSITIVE_INFINITY;
        for (int b = 0; b < p.branchCount(); b++) {
            double dx = p.branchX(b) - x;
            double dy = p.branchY(b) - y;
            double dz = p.branchZ(b) - z;
            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz) - p.branchRadius(b));
        }
        return Math.max(0.0, best);
    }

    @Test
    void aMoveIsWalkedInALineAtTheClientsSpeed() {
        TrackedPlayer p = entity(-1);
        p.onRelativeMove(96, 0, 0, 0); // 3 blocks
        p.tick(1);
        assertEquals((double) (1.0F / 3.0F) * 3.0, p.branchX(0), 0);
        // Work 3 of a player's 2 ticks: speed 1 + (1.5 - 1) / 2.
        p.tick(1);
        assertEquals(2.25, p.branchX(0), 0);
        p.tick(1);
        assertEquals(3.0, p.branchX(0), 0);
        assertEquals(1, p.branchCount());
        assertEquals(0.0, p.branchRadius(0), 0);
    }

    @Test
    void aSecondMoveWaitsBehindTheFirst() {
        TrackedPlayer p = entity(-1);
        p.onRelativeMove(96, 0, 0, 0);
        p.tick(1);
        p.onRelativeMove(0, 0, 96, 1);
        p.tick(2);
        // Still on its way to the first end; every other release turns towards the second at once.
        assertEquals(2.25, p.branchX(0), 0);
        assertEquals(0.0, p.branchZ(0), 0);
        p.tick(2);
        // Work 4.75: speed 1.25 + (2.375 - 1.25) / 2 = 1.8125, so 2.25 + 1.8125 - 3 ticks into the second.
        assertEquals(3.0, p.branchX(0), 0);
        assertEquals((double) (1.0625F / 3.0F) * 3.0, p.branchZ(0), 0);

        // A mob (update interval 3) speeds up less: 1 + (3 / 3 - 1) / 3 = 1, then 1 + (5 / 3 - 1) / 3.
        TrackedPlayer m = entity(54);
        m.onRelativeMove(96, 0, 0, 0);
        m.tick(1);
        m.onRelativeMove(0, 0, 96, 1);
        m.tick(2);
        assertEquals((double) (2.0F / 3.0F) * 3.0, m.branchX(0), 0);
        m.tick(2);
        assertEquals(3.0, m.branchX(0), 0);
        assertEquals(((2.0 + 1.0 + 2.0 / 9.0) - 3.0), m.branchZ(0), 1e-6);
    }

    @Test
    void aRotationIsAPauseBeforeTheNextMove() {
        TrackedPlayer p = entity(-1);
        p.onRotation(0);
        p.onRelativeMove(96, 0, 0, 0);
        p.tick(1);
        assertEquals(0.0, p.branchX(0), 0);
        // Work 5: speed 1 + (2.5 - 1) / 2 = 1.75; 1 + 1.75 - 2 ticks into the move.
        p.tick(1);
        assertEquals((double) (0.75F / 3.0F) * 3.0, p.branchX(0), 0);
    }

    @Test
    void restatingTheRunningTargetMayPauseOrNot() {
        for (boolean newRotation : new boolean[]{false, true}) {
            TrackedPlayer p = entity(-1);
            Client c = new Client(2);
            p.onRelativeMove(96, 0, 0, 0);
            c.update(3.0, 3);
            p.tick(1);
            c.tick();
            p.onRelativeMove(0, 0, 0, 1);
            if (newRotation) {
                c.update(3.0, 2);
            }
            p.onRelativeMove(96, 0, 0, 1);
            c.update(6.0, 3);
            for (int i = 0; i < 8; i++) {
                p.tick(2);
                c.tick();
                assertEquals(0.0, outside(p, c.x, 64.0, 0.0), 1e-9, newRotation + " tick " + i);
            }
            assertEquals(6.0, p.branchX(0), 1e-9);
            assertEquals(0.0, p.maxRadius(), 1e-9);
        }
    }

    /** The timing slack's norm: no tick of advance takes two queues with the same steps further apart. */
    @Test
    void noTickTakesTwoTimingsFurtherApart() {
        Random random = new Random(5);
        for (int n = 2; n <= 3; n++) {
            StepRows rows = new StepRows(1, n == 3);
            double kept = n == 3 ? 0.9354 : 0.8432;
            for (int i = 0; i < 200_000; i++) {
                float w1 = random.nextFloat() * 12.0F;
                float w2 = random.nextBoolean() ? w1 + (random.nextFloat() - 0.5F) : random.nextFloat() * 12.0F;
                float s1 = 1.0F + random.nextFloat() * 4.0F;
                float s2 = random.nextBoolean() ? s1 + (random.nextFloat() - 0.5F) : 1.0F + random.nextFloat() * 4.0F;
                double before = rows.norm(w1 - w2, s1 - s2);
                float t1 = rows.nextSpeed(s1, w1);
                float t2 = rows.nextSpeed(s2, w2);
                double after = rows.norm((w1 - t1) - (w2 - t2), t1 - t2);
                assertTrue(after <= before + 1e-5, n + ": " + before + " -> " + after);
                if (w1 >= n && w2 >= n) {
                    assertTrue(after <= kept * before + 1e-5, n + " with work: " + before + " -> " + after);
                }
            }
        }
    }

    /** Updates handled a tick earlier or later than sent: always inside a branch, and never lost. */
    @Test
    void uncertainTicksKeepTheClientInsideABranch() {
        for (int seed = 0; seed < 60; seed++) {
            Random random = new Random(seed);
            boolean mob = seed % 3 == 2;
            TrackedPlayer p = entity(mob ? 54 : -1);
            Client c = new Client(mob ? 3 : 2);
            double x = 0.0;
            double widest = 0.0;
            long seq = 0;
            long handled = 0;
            java.util.ArrayDeque<double[]> wire = new java.util.ArrayDeque<>();
            for (int t = 0; t < 600; t++) {
                seq++;
                if (t % (mob ? 3 : 2) == 0 && t < 560) {
                    int dx = 4 + random.nextInt(14);
                    x += dx / 32.0;
                    p.onRelativeMove(dx, 0, 0, seq);
                    wire.add(new double[]{x, seq});
                }
                // The client handles every transaction up to one of the last three, and the update after the last one
                // it answered or not.
                handled = Math.max(handled, seq - random.nextInt(3));
                while (!wire.isEmpty() && (wire.peek()[1] < handled
                        || wire.peek()[1] == handled && random.nextBoolean())) {
                    c.update(wire.poll()[0], 3);
                }
                c.tick();
                p.tick(handled);
                assertEquals(0.0, outside(p, c.x, 64.0, 0.0), 1e-9, "seed " + seed + " tick " + t);
                assertFalse(p.degraded());
                widest = Math.max(widest, p.maxRadius());
            }
            assertTrue(widest < 0.5, "seed " + seed + ": " + widest);
            assertEquals(x, p.branchX(0), 0);
            assertEquals(1, p.branchCount());
            assertEquals(0.0, p.maxRadius(), 0);
        }
    }

    @Test
    void trackingResumesAfterADismountAndAFarTeleport() {
        TrackedPlayer p = entity(-1);
        // Put down somewhere in this box, off its path.
        p.seatWithin(new double[]{-1.0, 64.0, -1.0, 1.0, 65.0, 1.0}, 0);
        assertTrue(p.degraded());
        for (int i = 0; i < 4; i++) {
            p.tick(1);
        }
        assertFalse(p.degraded());
        for (int i = 0; i < 10; i++) {
            p.tick(1);
            assertEquals(0.0, outside(p, 1.0, 65.0, -1.0), 1e-9, "it stays where it was put");
        }
        // The next move starts there: a line from the corner to 3 blocks on.
        Client c = new Client(2);
        c.x = 1.0;
        p.onRelativeMove(96, 0, 0, 1);
        c.update(3.0, 3);
        for (int i = 0; i < 12; i++) {
            p.tick(2);
            c.tick();
            double f = (c.x - 1.0) / 2.0;
            assertEquals(0.0, outside(p, c.x, 65.0 - f, -1.0 + f), 1e-9, "tick " + i);
        }
        assertEquals(1, p.branchCount());
        assertEquals(3.0, p.branchX(0), 0);
        assertEquals(0.0, p.branchRadius(0), 0);

        p.onTeleport(200 * 32, 64 * 32, 0, 2);
        assertTrue(p.degraded());
        for (int i = 0; i < 30; i++) {
            p.tick(3);
        }
        assertFalse(p.degraded());
        assertEquals(200.0, p.branchX(0), 0);
        assertEquals(0.0, p.branchRadius(0), 0);
    }

    @Test
    void aReplaySegmentStartsSomewhereInItsBox() {
        TrackedPlayer p = entity(-1);
        p.viewWithin(-1.0, 64.0, 0.0, 0.0, 64.0, 0.0);
        p.tick(1);
        assertEquals(0.0, outside(p, -1.0, 64.0, 0.0), 1e-9);
        for (int i = 0; i < 12; i++) {
            p.tick(1);
        }
        assertEquals(0.0, p.branchX(0), 0);
        assertEquals(0.0, p.branchRadius(0), 0);
    }

    /** More updates than a row has steps, then silence: the view widens and comes back to the last one. */
    @Test
    void aBurstLongerThanTheQueueIsStillCovered() {
        TrackedPlayer p = entity(-1);
        Client c = new Client(2);
        double x = 0.0;
        for (int i = 0; i < 30; i++) {
            int dx = i % 2 == 0 ? 40 : -24;
            x += dx / 32.0;
            p.onRelativeMove(dx, 0, 0, 0);
            c.update(x, 3);
        }
        for (int i = 0; i < 40; i++) {
            p.tick(1);
            c.tick();
            assertEquals(0.0, outside(p, c.x, 64.0, 0.0), 1e-9, "tick " + i);
        }
        assertEquals(x, p.branchX(0), 0);
        assertEquals(0.0, p.branchRadius(0), 0);
    }

    /** {@code SteppedInterpolationHandler} of 26.3 on one axis, written down from the decompiled client. */
    private static final class Client {
        private final java.util.ArrayDeque<double[]> steps = new java.util.ArrayDeque<>();
        private final int interval;
        private double last;
        private double end;
        private float current;
        private float remaining;
        private float speed = 1.0F;
        double x;

        Client(int interval) {
            this.interval = interval;
        }

        void update(double to, int ticks) {
            if (steps.isEmpty()) {
                last = x;
                current = 1.0F;
            }
            steps.add(new double[]{to, ticks});
            remaining += (float) ticks;
            end = to;
        }

        void tick() {
            if (steps.isEmpty()) {
                remaining = 0.0F;
                speed = 1.0F;
                return;
            }
            double shown = end;
            while (!steps.isEmpty()) {
                float ticks = (float) steps.peek()[1];
                if (current < ticks) {
                    shown = last + (double) (current / ticks) * (steps.peek()[0] - last);
                    break;
                }
                current -= ticks;
                last = steps.poll()[0];
            }
            x = shown;
            speed = speed + 1.0F / interval * (Math.max(remaining / interval, 1.0F) - speed);
            float ticks = speed;
            if (!(speed < remaining)) {
                ticks = remaining;
                speed = 1.0F;
            }
            current += ticks;
            remaining -= ticks;
        }
    }
}
