package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A client that handles many updates in one tick: after a pause, all that came meanwhile. */
class UpdateWalkTest {

    private static final int[] VIEWERS = {Protocols.V1_7_6, Protocols.V1_8, 107, 340, 404, 498, 578, 736, 754, 769,
            Protocols.V1_21_9, Protocols.V1_21_11, 775, 776, 777, 778};
    private static final int[] SERVERS = {Protocols.V1_8, Protocols.V1_21_11, 778};

    /** An entity that stands still, hops in place, walks or leaves a vehicle again and again. */
    private static void update(TrackedPlayer p, int kind, int i, Random r, long seq) {
        switch (kind) {
            case 0:
                p.onPosition(1.0D, 64.0D, 0.0D, seq);
                break;
            case 1:
                p.onPosition((i & 1) * 0.02D, 64.0D, 0.0D, seq);
                break;
            case 2:
                if ((i & 1) == 0) {
                    p.onRelativeMove(0, 0, 0, seq);
                } else {
                    p.onRotation(seq);
                }
                break;
            case 3:
                p.onPosition(0.2D * i, 64.0D, 0.0D, seq);
                break;
            default:
                if (r.nextInt(6) == 0) {
                    p.onPutOff();
                }
                update(p, r.nextInt(4), r.nextInt(3), r, seq);
        }
    }

    /** What may come on top of a limit: the work of one branch, which is not stopped halfway. */
    private static final int ONE_BRANCH = 4_096;

    @Test
    void oneEntityTakesItsWorkInATickAndNoMore() {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            Generation scratch = new Generation();
            for (int viewer : VIEWERS) {
                for (int server : SERVERS) {
                    for (int kind = 0; kind < 5; kind++) {
                        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
                        p.setVersion(viewer, server);
                        long seq = updates(p, kind, 120);
                        // Ticks it may have run without a packet, each after any of the updates; then the one it sent.
                        for (int i = 0; i <= EntityTracker.MAX_SKIPPED_TICKS; i++) {
                            boolean sent = i == EntityTracker.MAX_SKIPPED_TICKS;
                            p.tick(sent ? seq : 0L, seq, !sent, scratch, !sent);
                            assertTrue(scratch.work <= Generation.ENTITY_WORK + ONE_BRANCH, "work " + scratch.work);
                            assertTrue(p.branchCount() > 0);
                        }
                    }
                }
            }
        });
    }

    @Test
    void allEntitiesShareTheWorkOfATick() {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            for (int viewer : new int[] {Protocols.V1_8, 498, Protocols.V1_21_11, 778}) {
                Generation scratch = new Generation();
                EntityTracker tracker = new EntityTracker(scratch);
                tracker.setVersion(viewer, 778);
                long seq = 1L;
                for (int id = 0; id < 300; id++) {
                    tracker.onSpawn(id, 0, 64 * 32, 0, 0L);
                    seq = updates(tracker.get(id), id % 5, 120);
                }
                tracker.skippedTicks(0L, seq, EntityTracker.MAX_SKIPPED_TICKS, 1.0e18D, 0.0D, 0.0D);
                long took = Generation.VIEWER_WORK - scratch.left + scratch.work;
                assertTrue(took > Generation.VIEWER_WORK, "the limit was not met: " + took);
                assertTrue(took <= Generation.VIEWER_WORK + 300L * ONE_BRANCH / 4L, "work " + took);
                tracker.tick(seq, 0.0D, 0.0D);
                for (int id = 0; id < 300; id++) {
                    assertTrue(tracker.get(id).branchCount() > 0);
                }
            }
        });
    }

    private static long updates(TrackedPlayer p, int kind, int count) {
        Random r = new Random(kind);
        long seq = 1L;
        for (int i = 0; i < count; i++) {
            update(p, kind, i, r, seq++);
        }
        return seq;
    }

    @Test
    void thePossibilitiesStayFew() {
        int most = 0;
        for (int viewer : VIEWERS) {
            for (int run = 0; run < 200; run++) {
                TrackedPlayer p = run % 4 == 0 ? new TrackedPlayer(1, 54, 0, 64 * 32, 0, 0)
                        : new TrackedPlayer(1, 0, 64 * 32, 0, 0);
                p.setVersion(viewer);
                Random r = new Random(run);
                UpdateWalk walk = new UpdateWalk();
                walk.begin(new double[] {0.0D, 64.0D, 0.0D, 1.0D, 64.0D, 0.0D, run % 3 * 0.01D}, 0, r.nextInt(4));
                for (int i = 0; i < 100; i++) {
                    long from = p.queue.tail;
                    update(p, 4, i, r, i);
                    for (long u = from; u < p.queue.tail; u++) {
                        walk.handle(p, u);
                        most = Math.max(most, walk.count);
                    }
                }
            }
        }
        assertEquals(4, most);
    }
}
