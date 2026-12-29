package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.sim.ClientEntityView;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 26.3+ server's paths as its viewers walk them (docs/CLIENT-1.9.md "Other entities"): 26.3 ({@link StepRows}) and
 * 26.4 ({@link WeightRows}) queue every step with the ticks the server gave it, older ones go to the last one.
 */
class StatedStepsTest {

    /** Viewer and server: a 26.4 server also starts some packets at once ({@link Restarts}). */
    private static final int[][] PAIRS = {{Protocols.V26_3, Protocols.V26_3}, {Protocols.V26_4, Protocols.V26_3},
            {Protocols.V26_3, Protocols.V26_4}, {Protocols.V26_4, Protocols.V26_4}};

    /** A player or a mob, what its viewer shows, and the packets on their way to that viewer. */
    private static final class Pair {
        final TrackedPlayer tracked;
        final ClientEntityView shown;
        final ArrayDeque<Object[]> wire = new ArrayDeque<>();
        final Random random;
        final boolean restarts;
        double x;
        double z;

        Pair(int[] pair, boolean mob, long seed) {
            int protocol = pair[0];
            int server = pair[1];
            restarts = Protocols.statesStart(server);
            tracked = new TrackedPlayer(1, mob ? 54 : -1, 0, 64 * 32, 0, 0);
            tracked.setVersion(protocol, server);
            shown = new ClientEntityView(protocol, server, mob, seed);
            shown.spawnAt(0.0, 64.0, 0.0);
            random = new Random(seed);
        }

        /** One packet: a move or a position sync of 1 to 4 steps, or a rotation. */
        void send(long seq, boolean restates) {
            int kind = random.nextInt(8);
            if (kind == 0) {
                tracked.onRotation(seq);
                wire.add(new Object[]{seq, (Runnable) shown::rotation});
                return;
            }
            int steps = random.nextInt(3) == 0 ? 1 + random.nextInt(4) : 1;
            boolean atOnce = restarts && random.nextInt(3) == 0;
            if (atOnce) {
                tracked.onStartsAtOnce();
            }
            // Now and then to where it was going already, which a client may ignore.
            boolean restated = restates && steps == 1 && random.nextInt(6) == 0;
            Runnable[] reads = new Runnable[steps];
            for (int i = 0; i < steps; i++) {
                int ticks = steps == 1 ? 1 + random.nextInt(3) : 1;
                boolean more = i < steps - 1;
                int dx = restated ? 0 : random.nextInt(2400) - 600;
                int dz = restated ? 0 : random.nextInt(1200) - 600;
                tracked.onStep(ticks, more);
                if (kind == 1) {
                    double toX = x += dx / 4096.0;
                    double toZ = z += dz / 4096.0;
                    tracked.onPosition(toX, 64.0, toZ, seq);
                    reads[i] = () -> shown.syncStep(ticks, more, toX, 64.0, toZ);
                } else {
                    x += dx / 4096.0;
                    z += dz / 4096.0;
                    tracked.onDelta(dx, 0, dz, seq);
                    reads[i] = () -> shown.deltaStep(ticks, more, dx, 0, dz);
                }
            }
            wire.add(new Object[]{seq, (Runnable) () -> {
                if (atOnce) {
                    shown.startsAtOnce();
                }
                for (Runnable read : reads) {
                    read.run();
                }
            }});
        }

        double outside() {
            double best = Double.POSITIVE_INFINITY;
            for (int b = 0; b < tracked.branchCount(); b++) {
                double dx = tracked.branchX(b) - shown.x;
                double dy = tracked.branchY(b) - shown.y;
                double dz = tracked.branchZ(b) - shown.z;
                best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz) - tracked.branchRadius(b));
            }
            return Math.max(0.0, best);
        }
    }

    /** Every packet's tick is known: the viewer's own position to the last bit of its floats. */
    @Test
    void aKnownTickHasOnePosition() {
        for (int[] pair : PAIRS) {
            for (int seed = 0; seed < 40; seed++) {
                Pair p = new Pair(pair, seed % 2 == 1, seed);
                double widest = 0.0;
                for (int t = 0; t < 400; t++) {
                    if (t < 370 && t % (1 + seed % 3) == 0) {
                        p.send(t, false);
                        ((Runnable) p.wire.poll()[1]).run();
                    }
                    p.shown.tick();
                    p.tracked.tick(t + 1);
                    String at = Arrays.toString(pair) + " seed " + seed + " tick " + t;
                    assertEquals(0.0, p.outside(), 1e-9, at);
                    assertFalse(p.tracked.degraded(), at);
                    widest = Math.max(widest, p.tracked.maxRadius());
                }
                assertTrue(widest < 0.25, Arrays.toString(pair) + " seed " + seed + ": " + widest);
                assertEquals(p.x, p.tracked.branchX(0), 1e-4, Arrays.toString(pair) + " seed " + seed);
                assertEquals(p.z, p.tracked.branchZ(0), 1e-4, Arrays.toString(pair) + " seed " + seed);
            }
        }
    }

    /** Packets handled up to two ticks later than sent: the viewer is always inside a branch. */
    @Test
    void anUnknownTickKeepsTheViewerInsideABranch() {
        for (int[] pair : PAIRS) {
            for (int seed = 0; seed < 60; seed++) {
                Pair p = new Pair(pair, seed % 3 == 2, seed);
                long handled = 0;
                for (int t = 1; t <= 600; t++) {
                    if (t < 560 && t % 2 == 0) {
                        p.send(t, true);
                    }
                    handled = Math.max(handled, t - p.random.nextInt(3));
                    while (!p.wire.isEmpty() && ((long) p.wire.peek()[0] < handled
                            || (long) p.wire.peek()[0] == handled && p.random.nextBoolean())) {
                        ((Runnable) p.wire.poll()[1]).run();
                    }
                    p.shown.tick();
                    p.tracked.tick(handled);
                    String at = Arrays.toString(pair) + " seed " + seed + " tick " + t;
                    assertEquals(0.0, p.outside(), 1e-9, at);
                    assertFalse(p.tracked.degraded(), at);
                }
                assertEquals(0.0, Math.hypot(p.x - p.tracked.branchX(0), p.z - p.tracked.branchZ(0)), 1e-4,
                        Arrays.toString(pair) + " seed " + seed);
            }
        }
    }

    /** One step of 4 ticks is not four of 1: 26.3 walks what the server said, not three ticks a move. */
    @Test
    void theServersTicksPaceTheWalk() {
        TrackedPlayer p = new TrackedPlayer(1, -1, 0, 64 * 32, 0, 0);
        p.setVersion(Protocols.V26_3, Protocols.V26_3);
        p.onStep(8, false);
        p.onDelta(4096, 0, 0, 0);
        double last = 0.0;
        for (int i = 0; i < 12; i++) {
            p.tick(1);
            assertTrue(p.branchX(0) >= last);
            last = p.branchX(0);
        }
        assertEquals(1.0, last, 0);
        // The older viewer's three steps to the end of the packet.
        TrackedPlayer older = new TrackedPlayer(1, -1, 0, 64 * 32, 0, 0);
        older.setVersion(Protocols.V1_21_11, Protocols.V26_3);
        older.onStep(1, true);
        older.onDelta(8192, 0, 0, 0);
        older.onStep(1, false);
        older.onDelta(-4096, 0, 0, 0);
        older.tick(1);
        assertEquals(1.0 / 3.0, older.branchX(0), 1e-9);
        assertEquals(1, older.branchCount());
    }
}
