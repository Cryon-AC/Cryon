package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackedPlayerTest {

    private static double[] xs(TrackedPlayer p) {
        double[] out = new double[p.branchCount()];
        for (int i = 0; i < out.length; i++) {
            out[i] = p.branchX(i);
        }
        Arrays.sort(out);
        return out;
    }

    @Test
    void uncertainUpdateForksAndConverges() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        // Transaction 1 written, then a move of +1 block, then transaction 2.
        p.onRelativeMove(32, 0, 0, 1);

        p.tick(0); // nothing acknowledged: update certainly not processed
        assertArrayEquals(new double[]{0.0}, xs(p), 0);

        p.tick(1); // transaction 1 acknowledged, 2 not: update may or may not be processed
        assertArrayEquals(new double[]{0.0, 1.0 / 3.0}, xs(p), 1e-12);

        p.tick(2); // transaction 2 acknowledged: certainly processed
        assertArrayEquals(new double[]{1.0 / 3.0, 1.0 / 3.0 + (1.0 - 1.0 / 3.0) / 2.0}, xs(p), 1e-12);

        p.tick(2);
        p.tick(2);
        p.tick(2);
        assertArrayEquals(new double[]{1.0}, xs(p), 0);
        assertEquals(0, p.pendingUpdates());
    }

    @Test
    void viewBoundsHoldBranchesAndQueuedTargets() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.onRelativeMove(96, 0, 0, 0); // 3 blocks
        p.tick(1);                     // applied: at 1, heading for 3
        p.onRelativeMove(32, 0, 0, 1); // queued, not acknowledged: 4
        double[] b = new double[6];
        p.viewBounds(b);
        assertArrayEquals(new double[]{1.0, 64.0, 0.0, 4.0, 64.0, 0.0}, b, 1e-12);
    }

    @Test
    void viewWithinIsABallAroundTheBoxThatShrinksWithInterpolation() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.viewWithin(-1.0, 64.0, 0.0, 0.0, 64.0, 0.0);
        assertEquals(1, p.branchCount());
        assertEquals(-0.5, p.branchX(0), 1e-12);
        assertEquals(0.5, p.branchRadius(0), 1e-6);
        // A later box replaces it (it starts from the spawn's state).
        p.viewWithin(-0.2, 64.0, 0.0, 0.0, 64.0, 0.0);
        assertEquals(-0.1, p.branchX(0), 1e-12);
        assertEquals(0.1, p.branchRadius(0), 1e-6);
        // At rest the ball stays; from the next update on it shrinks like the interpolation.
        p.tick(1);
        assertEquals(0.1, p.branchRadius(0), 1e-6);
        p.onRelativeMove(32, 0, 0, 1);
        p.tick(2);
        assertEquals(0.1 * 2.0 / 3.0, p.branchRadius(0), 1e-6);
        assertFalse(p.degraded());
    }

    @Test
    void lookOnlyPacketRestartsInterpolationTowardsServerPosition() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        p.onRelativeMove(96, 0, 0, 0); // 3 blocks
        p.tick(1);
        assertArrayEquals(new double[]{1.0}, xs(p), 1e-12);
        p.onRelativeMove(0, 0, 0, 1); // look-only
        p.tick(2);
        // Increments reset to 3: 1 + (3 - 1) / 3
        assertArrayEquals(new double[]{1.0 + 2.0 / 3.0}, xs(p), 1e-12);
    }

    @Test
    void tinyTeleportKeepsCurrentPositionAsTarget() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        p.onTeleport(1, 0, 0, 0); // 1/32 block: not strictly below 0.03125, so it moves
        p.tick(1);
        assertArrayEquals(new double[]{1.0 / 32.0 / 3.0}, xs(p), 1e-12);

        TrackedPlayer q = new TrackedPlayer(2, 64, 0, 0, 0);
        q.onRelativeMove(-1, 0, 0, 0);
        q.tick(1); // x = 2 - (1/32)/3
        double before = q.branchX(0);
        q.onTeleport(64, 0, 0, 1); // within 1/32 of current position: target stays at current position
        q.tick(2);
        assertEquals(before, q.branchX(0), 0);
    }

    @Test
    void destroyIsForgottenOnlyAfterClientProcessedIt() {
        EntityTracker tracker = new EntityTracker();
        tracker.onSpawn(5, 0, 0, 0, 0);
        tracker.onDestroy(5, 3);
        tracker.tick(3);
        assertTrue(tracker.get(5) != null);
        tracker.tick(4);
        assertTrue(tracker.get(5) == null);
    }

    @Test
    void branchCountStaysBoundedUnderLongUncertainty() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        long seq = 0;
        for (int i = 0; i < 400; i++) {
            if (i % 2 == 0) {
                p.onRelativeMove(5, 0, 3, seq);
            }
            seq++;
            // Acknowledge lagging behind by one so every update is uncertain for a tick.
            p.tick(Math.max(0, seq - 1));
            assertTrue(p.branchCount() <= TrackedPlayer.MAX_BRANCHES);
        }
        assertFalse(p.degraded());
    }

    @Test
    void serverFixedPositionFollowsOutboundUpdates() {
        EntityTracker tracker = new EntityTracker();
        tracker.onSpawn(7, 100, 2048, -50, 0);
        tracker.onRelativeMove(7, 5, -3, 10, 0);
        tracker.onSpawn(8, 0, 0, 0, 0);
        tracker.onTeleport(8, 320, 64, -32, 0);
        int[] seen = new int[2];
        tracker.forEach(p -> {
            if (p.entityId() == 7) {
                assertArrayEquals(new int[]{105, 2045, -40},
                        new int[]{p.serverFixedX(), p.serverFixedY(), p.serverFixedZ()});
                seen[0]++;
            } else {
                assertArrayEquals(new int[]{320, 64, -32},
                        new int[]{p.serverFixedX(), p.serverFixedY(), p.serverFixedZ()});
                seen[1]++;
            }
        });
        assertArrayEquals(new int[]{1, 1}, seen);
    }

    /**
     * Review 2026-12-06 (C2): tracking lost by a queue overflow must resume while the target keeps moving, with a
     * radius that covers the lost history and then shrinks with the interpolation.
     */
    @Test
    void degradedResumesWhileTheTargetKeepsMoving() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        long seq = 1;
        for (int i = 0; i < 300; i++) {
            p.onRelativeMove(4, 0, 0, seq++);
            p.tick(0); // the client acknowledges nothing for 15 s
        }
        assertTrue(p.degraded());
        boolean resumed = false;
        for (int i = 0; i < 40; i++) {
            p.onRelativeMove(4, 0, 0, seq);
            p.tick(++seq); // every update certainly processed from now on, target never at rest
            if (!p.degraded() && !resumed) {
                resumed = true;
                assertTrue(p.branchRadius(0) > 0.0D, "the lost history is a distance, not forgotten");
            }
        }
        assertTrue(resumed);
        assertEquals(1, p.branchCount());
        assertTrue(p.branchRadius(0) < TrackedPlayer.MERGE_DISTANCE, "radius " + p.branchRadius(0));
    }

    /** Review 2026-12-06 (C8): a mass despawn larger than the removal scratch is removed in one tick. */
    @Test
    void massDespawnIsRemovedInOneTick() {
        EntityTracker tracker = new EntityTracker();
        for (int id = 1; id <= 100; id++) {
            tracker.onSpawn(id, 0, 0, 0, 0);
        }
        for (int id = 1; id <= 100; id++) {
            tracker.onDestroy(id, 1);
        }
        tracker.tick(2);
        assertEquals(0, tracker.size());
    }

    /** Review 2026-12-06 (C12): with several branches the path from them to the first fresh target is covered. */
    @Test
    void freshViewCoversTheFirstSegmentWithSeveralBranches() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        p.onRelativeMove(32, 0, 0, 1);
        p.tick(1); // may or may not have applied it: two branches
        assertEquals(2, p.branchCount());
        p.onRelativeMove(96, 0, 0, 3);
        double[] out = new double[64];
        int n = p.freshView(4, 2, true, out, 0, 16);
        assertTrue(n > 0);
        // Any point between the branches and the first fresh target (4.0) lies within some point's radius.
        for (double x = 0.0D; x <= 4.0D; x += 0.05D) {
            boolean covered = false;
            for (int i = 0; i < n && !covered; i++) {
                covered = Math.abs(out[4 * i] - x) <= out[4 * i + 3] + 1e-9D;
            }
            assertTrue(covered, "x " + x);
        }
    }

    /**
     * Review 2026-12-20: a held downlink with many queued moves used to return -1 (view too large, not judged). Now
     * every budget gives a view within it that still covers the whole path from the branches to the last target.
     */
    @Test
    void freshViewFitsAnyBudgetAndStillCoversThePath() {
        for (int max : new int[] {64, 24, 12, 4, 1}) {
            TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
            p.onRelativeMove(32, 0, 0, 1);
            p.tick(1);
            for (int i = 0; i < 30; i++) {
                p.onRelativeMove(16, 0, 0, 2 + i);
            }
            double[] out = new double[4 * max];
            int n = p.freshView(40, 2, true, out, 0, max);
            assertTrue(n > 0 && n <= max, "max " + max + " n " + n);
            for (double x = 0.0D; x <= 16.0D; x += 0.05D) {
                boolean covered = false;
                for (int i = 0; i < n && !covered; i++) {
                    double dx = out[4 * i] - x;
                    double dy = out[4 * i + 1];
                    double dz = out[4 * i + 2];
                    covered = Math.sqrt(dx * dx + dy * dy + dz * dz) <= out[4 * i + 3] + 1e-9D;
                }
                assertTrue(covered, "max " + max + " x " + x);
            }
        }
    }

    @Test
    void coarseTrackingCoversEveryExactCandidateAndBecomesExactNear() {
        TrackedPlayer exact = new TrackedPlayer(1, 0, 0, 0, 0);
        TrackedPlayer coarse = new TrackedPlayer(1, 0, 0, 0, 0);
        java.util.Random random = new java.util.Random(7);
        long seq = 0;
        long acked = 0;
        int coarseMax = 0;
        int exactMax = 0;
        for (int i = 0; i < 400; i++) {
            int dx = random.nextInt(19) - 9;
            int dz = random.nextInt(19) - 9;
            boolean moving = i < 360;
            if (moving) {
                exact.onRelativeMove(dx, 0, dz, seq);
                coarse.onRelativeMove(dx, 0, dz, seq);
            }
            seq++;
            // Jittery acknowledgements: up to 3 updates in flight, so candidates fork every tick.
            acked = Math.max(acked, seq - 1 - random.nextInt(3));
            exact.tick(acked);
            coarse.tick(acked, i < 200);
            assertFalse(coarse.degraded());
            for (int e = 0; e < exact.branchCount(); e++) {
                boolean covered = false;
                for (int c = 0; c < coarse.branchCount() && !covered; c++) {
                    double ex = exact.branchX(e) - coarse.branchX(c);
                    double ez = exact.branchZ(e) - coarse.branchZ(c);
                    covered = Math.sqrt(ex * ex + ez * ez) <= coarse.branchRadius(c) + exact.branchRadius(e) + 1e-9;
                }
                assertTrue(covered, "tick " + i + ": exact candidate " + e + " outside every coarse one");
            }
            if (i < 200) {
                coarseMax = Math.max(coarseMax, coarse.branchCount());
                exactMax = Math.max(exactMax, exact.branchCount());
            }
            if (i == 240) {
                // 40 exact ticks after coming near: the coarse spread is gone, it is no wider than the exact view.
                assertTrue(coarse.maxRadius() <= exact.maxRadius() + TrackedPlayer.MERGE_DISTANCE,
                        coarse.maxRadius() + " coarse vs " + exact.maxRadius() + " exact");
            }
        }
        assertTrue(coarseMax * 4 <= exactMax, coarseMax + " coarse vs " + exactMax + " exact candidates");
        // At rest the client has reached the last target either way: both views are the same point.
        assertArrayEquals(xs(exact), xs(coarse), 0);
        assertEquals(0.0D, coarse.maxRadius(), 0);
    }

    /** 1.14+ viewer: the sneak flag gives the crouching box once a later transaction is acknowledged, never before. */
    @Test
    void sneakFlagGivesTheCrouchingBoxOnceProcessed() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        p.setPoses(true);
        p.onFlags(2, 1);
        p.tick(1);
        assertEquals(Aabb.PLAYER_HEIGHT, p.height(), 0.0D);
        p.tick(2);
        assertEquals(1.5D, p.height(), 0.0D);
        p.onFlags(2 | 8, 2); // sprint bit only
        assertEquals(1.5D, p.height(), 0.0D);
        p.onFlags(8, 2); // standing again: the larger box at once
        assertEquals(Aabb.PLAYER_HEIGHT, p.height(), 0.0D);
        p.onFlags(2, 3);
        p.tick(4);
        assertEquals(1.5D, p.height(), 0.0D);
        p.setPoses(false);
        assertEquals(Aabb.PLAYER_HEIGHT, p.height(), 0.0D);
        p.setPoses(true);
        assertEquals(1.5D, p.height(), 0.0D);
    }

    @Test
    void mobsAndOldViewersKeepTheirBox() {
        TrackedPlayer old = new TrackedPlayer(1, 0, 0, 0, 0);
        old.onFlags(2, 0);
        old.tick(5);
        assertEquals(Aabb.PLAYER_HEIGHT, old.height(), 0.0D);
        TrackedPlayer zombie = new TrackedPlayer(2, 54, 0, 0, 0, 0);
        zombie.setPoses(true);
        zombie.onFlags(2, 0);
        zombie.tick(5);
        assertEquals(MobSizes.height(54), zombie.height(), 0.0D);
    }

    @Test
    void optionalTickKeepsTheEntityWhereItWasAndOneStepOn() {
        EntityTracker tracker = new EntityTracker();
        tracker.onSpawn(5, 0, 0, 0, 0);
        tracker.get(5).onRelativeMove(96, 0, 0, 0); // 3 blocks
        tracker.tick(1);
        assertArrayEquals(new double[]{1.0}, xs(tracker.get(5)), 1e-12);
        tracker.optionalTick(1, Double.NaN, Double.NaN);
        assertArrayEquals(new double[]{1.0, 2.0}, xs(tracker.get(5)), 1e-12);
        tracker.tick(1);
        assertArrayEquals(new double[]{2.0, 3.0}, xs(tracker.get(5)), 1e-12);
        tracker.tick(1);
        // At rest both have reached the target and merge.
        assertArrayEquals(new double[]{3.0}, xs(tracker.get(5)), 0);
        tracker.optionalTick(1, Double.NaN, Double.NaN);
        assertEquals(1, tracker.get(5).branchCount());
    }

    @Test
    void theFreshViewFollowsTheSneakFlag() {
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.setPoses(true);
        p.onFlags(2, 1);
        p.tick(2);
        assertTrue(p.startFresh());
        assertEquals(TrackedPlayer.CROUCHING_HEIGHT, p.fresh().height(), 0);
        p.onFlags(0, 3); // stands up while the client holds its answers
        p.tick(2);
        p.tickFresh(4, true, new TrackedPlayer.Generation());
        assertEquals(Aabb.PLAYER_HEIGHT, p.height(), 0);
        assertEquals(Aabb.PLAYER_HEIGHT, p.fresh().height(), 0);
    }
}
