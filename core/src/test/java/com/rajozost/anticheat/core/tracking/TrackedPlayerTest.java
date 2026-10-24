package com.rajozost.anticheat.core.tracking;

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
}
