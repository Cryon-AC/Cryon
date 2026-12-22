package com.rajozost.anticheat.core.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

/** {@link TrackedPlayer#fresh}: what a client that answers in time shows while this one holds its answers. */
class FreshViewTest {

    private static final int ID = 7;
    private final EntityTracker tracker = new EntityTracker();
    private long seq = 1;

    /** Ten server ticks of 0.25 blocks east, one transaction each; {@code answers}: the client answers them at once. */
    private void walk(boolean modern, boolean answers) {
        long acked = seq;
        for (int i = 0; i < 10; i++) {
            if (modern) {
                tracker.onDelta(ID, 1024, 0, 0, seq);
            } else {
                tracker.onRelativeMove(ID, 8, 0, 0, seq);
            }
            seq++;
            tracker.tick(answers ? seq : acked, 0.0D, 0.0D, seq);
        }
    }

    private void heldViewStaysBehind(boolean modern) {
        if (modern) {
            tracker.onSpawnAt(ID, 1.0D, 64.0D, 0.0D, 0);
        } else {
            tracker.onSpawn(ID, 32, 64 * 32, 0, 0);
        }
        tracker.tick(seq, 0.0D, 0.0D, seq);
        TrackedPlayer p = tracker.get(ID);
        walk(modern, true);
        assertNull(p.fresh(), "answers in time");
        double shown = p.branchX(0);
        walk(modern, false);
        assertEquals(shown + 0.25D * 2.0D, p.branchX(0), 0.26D, "the held view only finishes its last steps");
        assertNotNull(p.fresh());
        assertEquals(p.serverX() - 0.5D, p.fresh().branchX(0), 0.13D, "the fresh one follows every move");
        // A crouch on its way: judged in the larger box, as the held view is.
        p.onPose(ConnectionEvents.POSE_CROUCHING, seq);
        assertEquals(p.height(), p.fresh().height());
        for (int i = 0; i < 6; i++) {
            tracker.tick(seq, 0.0D, 0.0D, seq);
        }
        assertNull(p.fresh(), "both show the same again");
    }

    @Test
    void followsA18ServersMoves() {
        heldViewStaysBehind(false);
    }

    @Test
    void followsAModernServersMoves() {
        heldViewStaysBehind(true);
    }
}
