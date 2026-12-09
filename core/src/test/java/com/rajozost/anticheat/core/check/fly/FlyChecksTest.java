package com.rajozost.anticheat.core.check.fly;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FlyA/FlyB against a small simulated 1.8.9 client (vertical physics, a floor, optional ceilings and a step) through a
 * jittery network with knockback, jump boost and position omission. Legitimate clients must never fail; flying
 * clients must be confirmed.
 */
class FlyChecksTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final double FLOOR = 64.0D;
    private static final int SELF = 7;

    enum Cheat { NONE, HOVER, GLIDE, AIR_JUMP, FLY_UP, HOVER_STILL, GROUND_SPOOF, SPOOF_JUMP, NO_GROUND, NOFALL_PACKET }

    static final class Result {
        long failedA;
        long failedB;
        int confirmedA;
        int confirmedB;
        long judged;
        final List<String> details = new ArrayList<>();
    }

    private static final class Event implements Comparable<Event> {
        final long nanos;
        final long order;
        final Runnable action;

        Event(long nanos, long order, Runnable action) {
            this.nanos = nanos;
            this.order = order;
            this.action = action;
        }

        @Override
        public int compareTo(Event o) {
            return nanos != o.nanos ? Long.compare(nanos, o.nanos) : Long.compare(order, o.order);
        }
    }

    /** Blocks of the simulated world: a floor at {@link #FLOOR} and nothing else; FlyB sees exactly that. */
    private static final MotionView WORLD = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }

        @Override
        public boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minFeetY,
                                   double maxFeetY, long acked) {
            return minFeetY > FLOOR + 1.0E-3D;
        }
    };

    static Result simulate(long seed, int seconds, Cheat cheat, double ceiling, int downMs, int jitterMs) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        FlyChecks checks = new FlyChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.FLY_A) {
                r.failedA++;
                r.confirmedA += v.confirmed ? 1 : 0;
            } else {
                r.failedB++;
                r.confirmedB += v.confirmed ? 1 : 0;
            }
            if (r.details.size() < 5) {
                r.details.add(v.toString());
            }
        });
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(WORLD));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        // Client state (EntityPlayerSP).
        double[] s = {0.0D, FLOOR, 0.0D, 0.0D}; // x, y, z, motionY
        boolean[] ground = {true};
        double[] sent = {Double.NaN, Double.NaN, Double.NaN};
        int[] sinceSent = {0};
        int[] jumpLevel = {0};
        PriorityQueue<Event> inbox = new PriorityQueue<>();
        ctx.serverJoinGame(0L, SELF);
        short[] tx = {0};
        int ticks = seconds * 20;
        long uplink = 15 * MS;
        // The uplink is one TCP stream: packets arrive in the order the client sent them.
        long[] frame = {0};
        long[] lastArrival = {0};
        long[] lastDown = {0};
        double hover = Double.NaN;
        for (int t = 0; t < ticks; t++) {
            long now = t * TICK;
            // Server tick: a transaction, now and then knockback (with a transaction after it) or a jump boost.
            // The downlink is one TCP stream too.
            long down = Math.max((downMs + rnd.nextInt(jitterMs + 1)) * MS, lastDown[0] + 10 - now);
            lastDown[0] = now + down;
            short id = (short) -(1 + tx[0]++ % 30000);
            wire.add(new Event(now, order[0]++, () -> ctx.serverTransaction(now, 0, id, false)));
            inbox.add(new Event(now + down, order[0]++, () -> send(wire, order, lastArrival, frame[0] + uplink,
                    at -> ctx.clientTransaction(at, 0, id, true))));
            if (cheat == Cheat.NONE && rnd.nextInt(60) == 0) {
                int vy = 2000 + rnd.nextInt(2400);
                short after = (short) -(1 + tx[0]++ % 30000);
                wire.add(new Event(now + 1, order[0]++, () -> ctx.serverEntityVelocity(now + 1, SELF, 0, vy, 0)));
                wire.add(new Event(now + 2, order[0]++, () -> ctx.serverTransaction(now + 2, 0, after, false)));
                inbox.add(new Event(now + down + 1, order[0]++, () -> s[3] = vy / 8000.0D));
                inbox.add(new Event(now + down + 2, order[0]++, () -> send(wire, order, lastArrival,
                        frame[0] + uplink, at -> ctx.clientTransaction(at, 0, after, true))));
            }
            if (cheat == Cheat.NONE && rnd.nextInt(400) == 0) {
                int level = rnd.nextInt(3);
                wire.add(new Event(now + 3, order[0]++, () -> ctx.serverEntityEffect(now + 3, SELF, 8, level - 1)));
                inbox.add(new Event(now + down + 3, order[0]++, () -> jumpLevel[0] = level));
            }
            // Client frame: packets that arrived, then its tick.
            long clientNow = now + 30 * MS;
            frame[0] = clientNow;
            while (!inbox.isEmpty() && inbox.peek().nanos <= clientNow) {
                inbox.poll().action.run();
            }
            boolean moving = cheat != Cheat.HOVER_STILL && rnd.nextInt(4) != 0;
            boolean inAir = !ground[0];
            if (Math.abs(s[3]) < 0.005D) {
                s[3] = 0.0D;
            }
            if (ground[0] && rnd.nextInt(cheat == Cheat.NONE ? 8 : 3) == 0) {
                s[3] = FlyChecks.jumpMotion(jumpLevel[0]);
            }
            boolean spoof = false;
            if (inAir) {
                switch (cheat) {
                    case HOVER:
                    case HOVER_STILL:
                    case GROUND_SPOOF:
                        if (s[1] > FLOOR + 1.0D) {
                            s[3] = 0.0D;
                            spoof = cheat == Cheat.GROUND_SPOOF;
                        }
                        break;
                    case GLIDE:
                        if (s[3] < -0.05D) {
                            s[3] = -0.05D;
                        }
                        break;
                    case AIR_JUMP:
                        if (s[3] < 0.0D && rnd.nextInt(4) == 0) {
                            s[3] = FlyChecks.JUMP_MOTION;
                        }
                        break;
                    case FLY_UP:
                        if (s[1] < FLOOR + 6.0D) {
                            s[3] = 0.1D;
                        }
                        break;
                    case SPOOF_JUMP:
                        if (s[3] < 0.0D && rnd.nextInt(4) == 0) {
                            // Claims ground for one tick, then jumps from there.
                            spoof = true;
                            s[3] = 0.0D;
                        }
                        break;
                    default:
                        break;
                }
            }
            double intended = s[3];
            double dy = intended;
            if (s[1] + dy < FLOOR) {
                dy = FLOOR - s[1];
            }
            if (s[1] + 1.8D + dy > ceiling) {
                dy = Math.max(0.0D, ceiling - 1.8D - s[1]);
            }
            boolean collided = dy != intended;
            s[1] += dy;
            s[0] += moving ? 0.2D : 0.0D;
            ground[0] = (collided && intended < 0.0D) || spoof;
            if (collided) {
                s[3] = 0.0D;
            }
            s[3] = (s[3] - FlyChecks.GRAVITY) * FlyChecks.DRAG;
            if (cheat == Cheat.HOVER_STILL && hover != hover && inAir) {
                hover = s[1];
            }
            // onUpdateWalkingPlayer: the position only when it moved more than 0.03 or every 20 ticks.
            double ddx = s[0] - sent[0];
            double ddy = s[1] - sent[1];
            double ddz = s[2] - sent[2];
            boolean sendPos = sent[0] != sent[0] || ddx * ddx + ddy * ddy + ddz * ddz > 9.0E-4D || ++sinceSent[0] >= 20;
            if (sendPos) {
                sent[0] = s[0];
                sent[1] = s[1];
                sent[2] = s[2];
                sinceSent[0] = 0;
            }
            double x = s[0];
            double y = s[1];
            double z = s[2];
            // NoFall NoGround: never claims ground. NoFall Packet: claims ground once while falling fast.
            boolean g = cheat == Cheat.NO_GROUND ? false
                    : cheat == Cheat.NOFALL_PACKET && inAir && s[3] < -0.1D && rnd.nextInt(3) == 0 || ground[0];
            send(wire, order, lastArrival, clientNow + 1 + uplink + rnd.nextInt(jitterMs + 1) * MS,
                    at -> ctx.clientFlying(at, sendPos, x, y, z, true, 0.0F, 0.0F, g));
            while (!wire.isEmpty() && wire.peek().nanos <= now + TICK) {
                wire.poll().action.run();
            }
        }
        while (!wire.isEmpty()) {
            wire.poll().action.run();
        }
        r.judged = checks.judged();
        return r;
    }

    private static void send(PriorityQueue<Event> wire, long[] order, long[] lastArrival, long at,
                             java.util.function.LongConsumer packet) {
        long arrive = Math.max(at, lastArrival[0] + 1);
        lastArrival[0] = arrive;
        wire.add(new Event(arrive, order[0]++, () -> packet.accept(arrive)));
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{0, 0}, {40, 30}, {120, 120}};
        double[] ceilings = {Double.MAX_VALUE, FLOOR + 2.0D, FLOOR + 2.3D, FLOOR + 1.8D};
        long judged = 0;
        for (int seed = 0; seed < 12; seed++) {
            for (int[] net : networks) {
                for (double ceiling : ceilings) {
                    Result r = simulate(seed, 60, Cheat.NONE, ceiling, net[0], net[1]);
                    assertEquals(0, r.failedA + r.failedB, "seed " + seed + " ceiling " + ceiling + ": " + r.details);
                    judged += r.judged;
                }
            }
        }
        assertTrue(judged > 50_000, "judged " + judged);
    }

    @Test
    void flyingClientsAreConfirmed() {
        for (Cheat cheat : new Cheat[]{Cheat.HOVER, Cheat.GLIDE, Cheat.AIR_JUMP, Cheat.FLY_UP, Cheat.HOVER_STILL}) {
            Result r = simulate(3, 30, cheat, Double.MAX_VALUE, 40, 30);
            System.out.printf("FlyA %-12s %4d failed, %4d confirmed, %5d judged%n", cheat, r.failedA, r.confirmedA,
                    r.judged);
            assertTrue(r.confirmedA > 0, cheat + ": " + r.failedA + " failed, " + r.details);
        }
    }

    @Test
    void groundSpoofIsFlyB() {
        Result hover = simulate(5, 30, Cheat.GROUND_SPOOF, Double.MAX_VALUE, 40, 30);
        System.out.printf("FlyB ground spoof hover: %d failed, %d confirmed; FlyA %d failed%n", hover.failedB,
                hover.confirmedB, hover.failedA);
        assertTrue(hover.confirmedB > 0, "ground spoof hover: " + hover.details);
        Result jump = simulate(5, 30, Cheat.SPOOF_JUMP, Double.MAX_VALUE, 40, 30);
        System.out.printf("FlyB air jump with ground spoof: %d failed, %d confirmed; FlyA %d failed%n", jump.failedB,
                jump.confirmedB, jump.failedA);
        assertTrue(jump.confirmedB > 0, "air jump with ground spoof: " + jump.details);
    }

    @Test
    void stepIsCaught() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "step");
        List<Violation> seen = new ArrayList<>();
        FlyChecks checks = new FlyChecks(CheckConfig::defaults, seen::add);
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0L, SELF);
        double y = FLOOR;
        long t = 0;
        // Walking up stairs and slabs (0.5) and down by the ground motion passes; Step 1.0 and ReverseStep fail.
        double[] moves = {0, 0, 0.5, 0, 0.5, 0, (double) 0.6F, 0, FlyChecks.RESET_MOTION, 0, 1.0, 0, 1.0, 0, -0.5, 0, -1.0};
        for (double dy : moves) {
            y += dy;
            t += TICK;
            ctx.clientFlying(t, true, 0.0, y, 0.0, true, 0.0F, 0.0F, true);
        }
        assertEquals(2, checks.stepFailures(CheckType.STEP_A), seen.toString());
        assertEquals(2, checks.stepFailures(CheckType.STEP_B), seen.toString());
        assertTrue(checks.stepViolations(CheckType.STEP_A) > 0);
    }

    /**
     * 2026-12-09, join-timer trace: right after the join the client stands in a chunk it has not loaded and falls a
     * constant 0.098 from its first move; a slower fall in the same ticks still fails.
     */
    @Test
    void joinInUnloadedChunkFallsAtConstantSpeed() {
        for (double dy : new double[]{FlyChecks.UNLOADED_MOTION, -0.05D}) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "join");
            List<Violation> seen = new ArrayList<>();
            FlyChecks checks = new FlyChecks(CheckConfig::defaults, seen::add);
            ctx.addTickListener(checks);
            ctx.addMotionListener(checks);
            ctx.addTickListener((p, n) -> checks.drain(WORLD));
            ctx.serverJoinGame(0L, SELF);
            double y = FLOOR + 10.0D;
            for (int t = 1; t <= 12; t++) {
                ctx.clientFlying(t * TICK, true, 0.0, y, 0.0, true, 0.0F, 0.0F, false);
                y += dy;
            }
            long failed = seen.stream().filter(v -> v.check == CheckType.FLY_A).count();
            if (dy == FlyChecks.UNLOADED_MOTION) {
                assertEquals(0, failed, seen.toString());
            } else {
                assertTrue(failed > 0, "glide " + dy);
            }
        }
    }

    @Test
    void noFallIsCaught() {
        for (Cheat cheat : new Cheat[]{Cheat.NO_GROUND, Cheat.NOFALL_PACKET}) {
            Result r = simulate(9, 30, cheat, Double.MAX_VALUE, 40, 30);
            System.out.printf("NoFall %-13s FlyA %d failed / %d confirmed, FlyB %d / %d%n", cheat, r.failedA,
                    r.confirmedA, r.failedB, r.confirmedB);
            assertTrue(r.confirmedA + r.confirmedB > 0, cheat + ": " + r.details);
        }
    }

    /**
     * The owner 2026-10-30: FlyB failed while jumping around. moveEntity moves y first, so a landing is decided over the
     * box where the tick started; the feet then slide past the edge with onGround=true.
     */
    @Test
    void landingThatSlidesOffAnEdgeIsSupported() {
        double edge = 3.6D;
        MotionView ledge = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minFeetY,
                                       double maxFeetY, long acked) {
                // A floor at FLOOR only for x < edge.
                return !(minX < edge && minFeetY <= FLOOR + 1.0E-3D && maxFeetY >= FLOOR - 1.0E-3D);
            }
        };
        int[] failed = {0};
        FlyChecks checks = new FlyChecks(CheckConfig::defaults, v -> failed[0]++);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(ledge));
        ctx.serverJoinGame(0L, SELF);
        double dx = 0.3D;
        double x = 0.6D;
        double y = FLOOR;
        double motion = FlyChecks.RESET_MOTION;
        boolean ground = true;
        boolean landedPastEdge = false;
        long t = 0;
        for (int tick = 0; tick < 40 && !landedPastEdge; tick++) {
            if (Math.abs(motion) < FlyChecks.MIN_MOTION) {
                motion = 0.0D;
            }
            if (ground && tick == 4) {
                motion = FlyChecks.jumpMotion(0);
            }
            double dy = motion;
            // The y move first, over the box where the tick starts.
            boolean overFloor = x - FlyChecks.HALF_WIDTH < edge;
            boolean collided = false;
            if (overFloor && y + dy < FLOOR) {
                dy = FLOOR - y;
                collided = true;
            }
            y += dy;
            ground = collided && motion < 0.0D;
            if (collided) {
                motion = 0.0D;
            }
            motion = (motion - FlyChecks.GRAVITY) * FlyChecks.DRAG;
            if (tick >= 4) {
                x += dx;
            }
            landedPastEdge = ground && x - FlyChecks.HALF_WIDTH >= edge;
            ctx.clientFlying(t += TICK, true, x, y, 0.5D, true, 0.0F, 0.0F, ground);
        }
        assertTrue(landedPastEdge, "the jump should land with the feet past the edge");
        assertEquals(0, failed[0]);
    }

    @Test
    void jumpMotionMatchesTheClient() {
        assertEquals((double) 0.42F, FlyChecks.jumpMotion(0));
        assertEquals((double) 0.42F + (double) (2.0F * 0.1F), FlyChecks.jumpMotion(2));
    }
}
