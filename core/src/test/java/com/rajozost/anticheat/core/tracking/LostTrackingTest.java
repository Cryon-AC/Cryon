package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.sim.ClientEntityView;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lost tracking ({@link TrackedPlayer#degraded}) against a reference client with a delay, and an entity that never
 * stands still: the model holds the shown place at every moment, and is exact again soon after the client has
 * processed what was lost, however many newer updates are on their way.
 */
class LostTrackingTest {

    private static final int MOVE = 0;
    private static final int TELEPORT = 1;
    private static final int LOOK = 2;
    private static final int TRANSACTION = 3;
    private static final int SEAT = 4;

    /** How tracking is lost: too many updates without an answer, no branch left for a view, a dismount. */
    private static final int FREEZE = 0;
    private static final int LOSE = 1;
    private static final int DISMOUNT = 2;

    private static final int[] PROTOCOLS = {Protocols.V1_8, Protocols.V1_7_6, Protocols.V1_9, 340, Protocols.V1_15,
            Protocols.V1_16_2, Protocols.V1_20_2, Protocols.V1_21_2, Protocols.V1_21_9};
    @Test
    void aMovingEntityIsExactAgainOnceTheClientPassedWhatWasLost() {
        int later = 0;
        int wide = 0;
        for (int seed = 0; seed < 1_350; seed++) {
            int protocol = PROTOCOLS[seed % PROTOCOLS.length];
            int how = seed / PROTOCOLS.length % 3;
            Run run = new Run(seed, protocol);
            run.run(how, "seed " + seed + " protocol " + protocol + " loss " + how);
            later += run.later;
            wide += run.wide;
        }
        // Two models that merge their branches differently now and then differ for a tick.
        assertTrue(wide * 1000 < later, wide + " of " + later);
    }

    /** One entity on one connection. */
    private static final class Run {
        private final Random r;
        private final int protocol;
        private final TrackedPlayer model;
        /** The same updates, never lost. */
        private final TrackedPlayer known;
        private final ClientEntityView client;
        private final ArrayDeque<int[]> wire = new ArrayDeque<>();
        private final int[] at = {0, 64 * 32, 0};
        private long sent;
        private long acked;
        /** Ticks after the recovery, and those with a wider ball than a model that lost nothing. */
        private int later;
        private int wide;

        Run(long seed, int protocol) {
            r = new Random(seed);
            this.protocol = protocol;
            known = new TrackedPlayer(7, at[0], at[1], at[2], -1);
            known.setVersion(protocol);
            model = new TrackedPlayer(7, at[0], at[1], at[2], -1);
            model.setVersion(protocol);
            client = new ClientEntityView(protocol, false, seed);
            client.spawn(at[0], at[1], at[2]);
        }

        private void write(int kind, int a, int b, int c) {
            wire.add(new int[]{kind, a, b, c});
        }

        private void transaction() {
            sent++;
            write(TRANSACTION, 0, 0, 0);
        }

        private void move() {
            int dx = 4 + r.nextInt(5);
            int dz = r.nextInt(9) - 4;
            at[0] += dx;
            at[2] += dz;
            model.onRelativeMove(dx, 0, dz, sent);
            known.onRelativeMove(dx, 0, dz, sent);
            write(MOVE, dx, 0, dz);
        }

        private void dismount() {
            int[] seat = {at[0] + r.nextInt(97) - 48, at[1] + r.nextInt(33), at[2] + r.nextInt(97) - 48};
            double[] box = new double[6];
            for (int i = 0; i < 3; i++) {
                box[i] = seat[i] / 32.0D - 0.5D;
                box[i + 3] = seat[i] / 32.0D + 0.5D;
            }
            model.seatWithin(box, sent);
            write(SEAT, seat[0], seat[1], seat[2]);
        }

        /** One server tick: a move every second one, now and then a look or a teleport, between two transactions. */
        private void server(int tick) {
            transaction();
            if (tick % 2 == 0) {
                move();
            }
            if (r.nextInt(8) == 0) {
                model.onRotation(sent);
                known.onRotation(sent);
                write(LOOK, 0, 0, 0);
            }
            if (r.nextInt(60) == 0) {
                model.onTeleport(at[0], at[1], at[2], sent);
                known.onTeleport(at[0], at[1], at[2], sent);
                write(TELEPORT, at[0], at[1], at[2]);
            }
            transaction();
        }

        /** The client reads all but the last {@code keep} packets and ends its tick. */
        private void client(int keep, String what) {
            while (wire.size() > keep) {
                int[] p = wire.poll();
                if (p[0] == MOVE) {
                    client.move(p[1], p[2], p[3]);
                } else if (p[0] == TELEPORT) {
                    client.teleport(p[1], p[2], p[3]);
                } else if (p[0] == LOOK) {
                    client.rotation();
                } else if (p[0] == TRANSACTION) {
                    acked++;
                } else {
                    client.x = p[1] / 32.0D;
                    client.y = p[2] / 32.0D;
                    client.z = p[3] / 32.0D;
                }
            }
            client.tick();
            model.tick(acked);
            known.tick(acked);
            assertHolds(what);
        }

        private void assertHolds(String what) {
            double outside = Double.POSITIVE_INFINITY;
            if (model.degraded()) {
                double[] box = new double[6];
                model.positionBox(false, box);
                outside = Math.max(Math.max(beyond(client.x, box, 0), beyond(client.y, box, 1)), beyond(client.z, box, 2));
            }
            for (int b = 0; b < model.branchCount() && !model.degraded(); b++) {
                double d = TrackedPlayer.squared(model.branchX(b) - client.x, model.branchY(b) - client.y,
                        model.branchZ(b) - client.z);
                outside = Math.min(outside, Math.sqrt(d) - model.branchRadius(b));
            }
            assertTrue(outside < 1.0e-6D, what + ": shown " + outside + " outside");
        }

        private static double beyond(double v, double[] box, int axis) {
            return Math.max(box[axis] - v, v - box[axis + 3]);
        }

        void run(int how, String what) {
            int lag = 3 + r.nextInt(30);
            int jitter = 1 + r.nextInt(8);
            int freeze = how == FREEZE ? 520 + r.nextInt(100) : 0;
            int lostAt = 20 + freeze;
            // A release where a look stops the entity on its way takes longer to get there.
            int soon = lag + jitter + (Protocols.rotationOnly(protocol) == Protocols.ROTATION_STOPS ? 80 : 25);
            for (int tick = 0; tick < lostAt + soon + 30; tick++) {
                server(tick);
                if (tick == lostAt && how == LOSE) {
                    model.lose();
                } else if (tick == lostAt && how == DISMOUNT) {
                    dismount();
                }
                boolean frozen = tick >= 20 && tick < lostAt;
                client(frozen ? Integer.MAX_VALUE : lag + r.nextInt(jitter), what + " tick " + (tick - lostAt));
                if (tick == lostAt - 1 && how == FREEZE) {
                    assertTrue(model.degraded(), what);
                }
                if (tick >= lostAt + soon) {
                    assertFalse(model.degraded(), what + " tick " + (tick - lostAt));
                    double wider = model.maxRadius() - known.maxRadius();
                    later++;
                    wide += wider < 0.05D ? 0 : 1;
                }
            }
        }
    }
}
