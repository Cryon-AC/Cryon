package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.sim.ClientEntityView;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An entity put off a vehicle no model follows ({@link TrackedPlayer#onPutOff}, {@link RidingTracker#unplace}) against
 * a reference client: a server writes moves, looks, a ride and its end, and the client handles them later, in whatever
 * bunches, and interpolates as its release does. The model has to hold the shown place whenever it claims to know it,
 * and soon after the ride it has to know it as well as a model of an entity that never rode, although the entity never
 * stands still.
 */
class PutOffTest {

    private static final int ID = 7;
    private static final int BOAT = 99;
    private static final int MOVE = 0;
    private static final int LOOK = 1;
    private static final int TELEPORT = 2;
    private static final int MOUNT = 3;
    private static final int DISMOUNT = 4;
    private static final int TRANSACTION = 5;

    /** What the client shows: a target and the steps left towards it, or the seat while it rides. */
    private static final class Shown {
        final int protocol;
        final double[] at = new double[3];
        final double[] to = new double[3];
        final double[] server = new double[3];
        int steps;
        boolean rides;
        /** The releases whose steps are no target and a count (26.3+), or null. */
        final ClientEntityView view;
        final int[] fixed;

        Shown(int protocol, int[] fixed) {
            this.protocol = protocol;
            this.fixed = fixed.clone();
            view = protocol >= Protocols.V26_3 ? new ClientEntityView(protocol, false, fixed[0]) : null;
            if (view != null) {
                view.spawn(fixed[0], fixed[1], fixed[2]);
            }
            for (int i = 0; i < 3; i++) {
                at[i] = server[i] = fixed[i] / 32.0D;
            }
        }

        void handle(int[] packet, double[] vehicle) {
            if (view != null && packet[0] <= TELEPORT) {
                if (packet[0] == MOVE) {
                    view.move(packet[1] - fixed[0], packet[2] - fixed[1], packet[3] - fixed[2]);
                } else if (packet[0] == TELEPORT) {
                    view.teleport(packet[1], packet[2], packet[3]);
                } else {
                    view.rotation();
                }
                System.arraycopy(packet, 1, fixed, 0, 3);
                fromView();
                return;
            }
            switch (packet[0]) {
                case MOVE:
                case TELEPORT:
                    boolean near = true;
                    double distance = 0.0D;
                    for (int i = 0; i < 3; i++) {
                        server[i] = packet[1 + i] / 32.0D;
                        double d = Math.abs(at[i] - server[i]);
                        near &= d < (i == 1 ? 0.015625D : 0.03125D);
                        distance += d * d;
                    }
                    boolean teleport = packet[0] == TELEPORT;
                    if (teleport && near && Protocols.nearTeleportStays(protocol)) {
                        target(at, 0.0D);
                    } else {
                        target(server, teleport ? Protocols.teleportLift(protocol) : 0.0D);
                        if (teleport && distance > 4096.0D && Protocols.teleportSnapsFar(protocol)) {
                            System.arraycopy(to, 0, at, 0, 3);
                        }
                    }
                    break;
                case LOOK:
                    int rule = Protocols.rotationOnly(protocol);
                    if (rule == Protocols.ROTATION_TO_SERVER) {
                        target(server, 0.0D);
                    } else if (rule == Protocols.ROTATION_TO_TARGET && steps > 0) {
                        steps = 3;
                    } else {
                        target(at, 0.0D);
                    }
                    break;
                case MOUNT:
                    rides = true;
                    break;
                case DISMOUNT:
                    // Entity.mountEntity(null): on top of the vehicle, target and steps as they were.
                    rides = false;
                    seat(vehicle);
                    break;
                default:
                    break;
            }
        }

        private void seat(double[] vehicle) {
            System.arraycopy(vehicle, 0, at, 0, 3);
            if (view != null) {
                view.x = at[0];
                view.y = at[1];
                view.z = at[2];
            }
        }

        private void fromView() {
            at[0] = view.x;
            at[1] = view.y;
            at[2] = view.z;
        }

        private void target(double[] place, double lift) {
            to[0] = place[0];
            to[1] = place[1] + lift;
            to[2] = place[2];
            steps = 3;
        }

        void tick(double[] vehicle) {
            if (view != null) {
                view.tick();
                fromView();
            }
            for (int i = 0; i < 3 && steps > 0; i++) {
                at[i] += (to[i] - at[i]) / steps;
            }
            steps = Math.max(0, steps - 1);
            if (rides) {
                seat(vehicle);
            }
        }
    }

    /** One entity on one connection, a client tick at a time. */
    private static final class Run {
        final Random r;
        final int[] fixed = {0, 64 * 32, 0};
        final double[] vehicle = {0.0D, 64.0D, 0.0D};
        final ArrayDeque<int[]> wire = new ArrayDeque<>();
        final TrackedPlayer model;
        /** The same updates without the ride. */
        final TrackedPlayer walker;
        final RidingTracker riding = new RidingTracker();
        final Shown shown;
        long sent;
        long acked;
        /** Shown places the model claimed to know. */
        int judged;
        /** Teleports beside the first one after the ride. */
        int teleports;

        Run(long seed, int protocol) {
            r = new Random(seed);
            model = new TrackedPlayer(ID, fixed[0], fixed[1], fixed[2], -1);
            model.setVersion(protocol);
            walker = new TrackedPlayer(ID, fixed[0], fixed[1], fixed[2], -1);
            walker.setVersion(protocol);
            shown = new Shown(protocol, fixed);
        }

        void write(int kind) {
            switch (kind) {
                case MOVE:
                    int dx = r.nextInt(17) - 8;
                    int dy = r.nextInt(5) - 2;
                    int dz = r.nextInt(17) - 8;
                    fixed[0] += dx;
                    fixed[1] += dy;
                    fixed[2] += dz;
                    model.onRelativeMove(dx, dy, dz, sent);
                    walker.onRelativeMove(dx, dy, dz, sent);
                    break;
                case LOOK:
                    model.onRotation(sent);
                    walker.onRotation(sent);
                    break;
                case TELEPORT:
                    riding.placed(ID, sent);
                    model.onTeleport(fixed[0], fixed[1], fixed[2], sent);
                    walker.onTeleport(fixed[0], fixed[1], fixed[2], sent);
                    break;
                case MOUNT:
                    riding.onAttach(ID, BOAT, sent, acked);
                    break;
                case DISMOUNT:
                    riding.onAttach(ID, -1, sent, acked);
                    riding.unplace(ID);
                    model.onPutOff();
                    break;
                default:
                    sent++;
                    break;
            }
            wire.add(new int[]{kind, fixed[0], fixed[1], fixed[2]});
        }

        /**
         * The client handles all but up to {@code backlog} of the packets written, clicks (mouse-over comes before the
         * tick moves the entities) and ends the tick.
         */
        void clientTick(int backlog, String what) {
            int keep = Math.min(wire.size(), r.nextInt(backlog + 1));
            while (wire.size() > keep) {
                int[] packet = wire.poll();
                if (packet[0] == TRANSACTION) {
                    acked++;
                }
                shown.handle(packet, vehicle);
            }
            check(what + " click");
            shown.tick(vehicle);
            model.tick(acked);
            walker.tick(acked);
            riding.onTick(acked);
            check(what);
        }

        private void check(String what) {
            if (riding.possiblyRiding(ID, acked)) {
                return;
            }
            judged++;
            if (model.degraded()) {
                assertTrue(maySnap(), what);
                double[] box = new double[6];
                model.positionBox(false, box);
                for (int i = 0; i < 3; i++) {
                    assertTrue(shown.at[i] >= box[i] - 1.0e-6D && shown.at[i] <= box[i + 3] + 1.0e-6D, what);
                }
                return;
            }
            double best = Double.POSITIVE_INFINITY;
            for (int b = 0; b < model.branchCount(); b++) {
                double dx = model.branchX(b) - shown.at[0];
                double dy = model.branchY(b) - shown.at[1];
                double dz = model.branchZ(b) - shown.at[2];
                best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz) - model.branchRadius(b));
            }
            assertTrue(best < 1.0e-6D, what + ": shown " + best + " outside every ball");
        }

        /** A second teleport while the first still leads there: whether a 1.21.2+ client snaps to it is open. */
        boolean maySnap() {
            return teleports > 0 && Protocols.teleportSnapsFar(shown.protocol);
        }

        static double radius(TrackedPlayer p) {
            double most = 0.0D;
            for (int b = 0; b < p.branchCount(); b++) {
                most = Math.max(most, p.branchRadius(b));
            }
            return most;
        }
    }

    private static final int[] PROTOCOLS = {Protocols.V1_8, Protocols.V1_7_6, Protocols.V1_9, 340, Protocols.V1_15,
            Protocols.V1_16_2, Protocols.V1_20_2, Protocols.V1_21_2, Protocols.V1_21_9, Protocols.V26_3, Protocols.V26_4};

    @Test
    void theShownPlaceIsHeldAndSoonExactAgain() {
        int judged = 0;
        int exact = 0;
        for (int scenario = 0; scenario < 3_000; scenario++) {
            int protocol = PROTOCOLS[scenario % PROTOCOLS.length];
            Run run = new Run(scenario, protocol);
            Random r = run.r;
            int backlog = r.nextInt(12);
            String what = "scenario " + scenario + " protocol " + protocol;
            int rideAt = 5 + r.nextInt(20);
            int leaveAt = rideAt + 1 + r.nextInt(30);
            // The tracker writes the first position after the ride with its next update of the entity.
            int placeAt = leaveAt + r.nextInt(3);
            int every = 1 + r.nextInt(3);
            // Releases where a look stops the entity on its way take longer to get there. In 26.3 nothing restarts, so
            // what the ride left open in its timing ends when the entity stands still for a moment (StepRows).
            int soon = Protocols.rotationOnly(protocol) == Protocols.ROTATION_STOPS ? 90 : 35;
            int stands = Protocols.queuedInterpolation(protocol) ? placeAt + 10 : Integer.MAX_VALUE;
            for (int tick = 0; tick < placeAt + soon + 5; tick++) {
                if (r.nextInt(3) > 0) {
                    run.write(TRANSACTION);
                }
                if (tick == rideAt) {
                    run.write(MOUNT);
                }
                if (tick >= rideAt && tick < leaveAt) {
                    run.vehicle[0] += r.nextDouble() * 8.0D - 1.0D;
                    run.vehicle[2] += r.nextDouble() * 8.0D - 1.0D;
                }
                if (tick == leaveAt) {
                    run.write(DISMOUNT);
                }
                if (tick == placeAt) {
                    // On top of the vehicle as the server has it: the client's may be a little or far off.
                    double off = r.nextInt(3) == 0 ? 0.0D : r.nextInt(3) == 0 ? 60.0D : 0.05D;
                    if (run.shown.view != null && off > 10.0D) {
                        // Within 64 blocks: beyond, Entity.snapTo leaves a running interpolation as it is, and the
                        // client shows the entity on its old way again until its next update (not modelled: no vehicle
                        // is that far from where the server puts its rider).
                        off = 10.0D;
                    }
                    run.fixed[0] = (int) Math.floor((run.vehicle[0] + off * r.nextGaussian()) * 32.0D);
                    run.fixed[1] = (int) Math.floor(run.vehicle[1] * 32.0D);
                    run.fixed[2] = (int) Math.floor((run.vehicle[2] + off * r.nextGaussian()) * 32.0D);
                    run.write(TELEPORT);
                } else if (tick < rideAt || tick > placeAt) {
                    if (tick % every == 0 && tick < stands) {
                        run.write(MOVE);
                    }
                    if (r.nextInt(200) == 0) {
                        run.write(TELEPORT);
                        run.teleports++;
                    }
                }
                if (r.nextInt(6) == 0 && tick != leaveAt) {
                    run.write(LOOK);
                }
                if (r.nextBoolean()) {
                    run.write(TRANSACTION);
                }
                run.clientTick(backlog, what + " tick " + (tick - leaveAt));
                if (tick >= placeAt + soon && !run.maySnap()) {
                    double radius = Run.radius(run.model);
                    assertTrue(radius < Run.radius(run.walker) + 0.05D, what + " radius " + radius);
                    exact++;
                }
            }
            judged += run.judged;
        }
        assertTrue(judged > 200_000, "places judged: " + judged);
        assertTrue(exact > 13_000, "ticks as exact as without the ride: " + exact);
    }
}
