package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A simulated 1.8.9 client that may fly, behind lag, against the predictor fed by {@link ClientFlight} from the
 * packets the server sees ({@code S39} with the transaction before it, {@code C13} before the tick's flying packet).
 *
 * <p>Two servers: an admin's {@code /fly} (flight allowed all the time, the client toggles it freely and stops when it
 * lands) and a double-jump plugin (flight allowed on the ground; the toggle is cancelled at once: the server answers
 * the {@code C13} with an {@code S39} that stops the flight and takes the permission until the player lands).
 */
class FlightPredictionTest {

    enum Cheat {
        NONE,
        /** Fly module: flies without a C13 (isFlying set locally) whenever it is in the air. */
        FLY_NO_PACKET,
        /** Flies 40 % faster horizontally than the fly speed allows. */
        FLY_SPEED,
        /** Ignores the server's S39 that stops the flight (keeps flying after a cancelled double jump). */
        IGNORE_STOP,
        /** Climbs faster than the fly speed lets the jump key (vertical 0.6 a tick). */
        FLY_UP,
        /**
         * Fly module on a server that never allows flight: sets {@code isFlying} in the air and sends the C13 a toggle
         * would send, so that the flight physics would explain it.
         */
        FLY_C13
    }

    static final class Outcome {
        long judged;
        long flyingJudged;
        long failed;
        long flyingTicks;
        double maxLegit;
        /** Judged ticks the checks on the prediction would fail: GroundSpoofA/B, SprintA (omni), SprintB. */
        long derived;
        /** Ticks with flight allowed that walked (a double-jump hub between jumps), judged strictly. */
        long allowedWalking;
    }

    static long DEBUG_SEED = -1;
    static int DEBUG_FROM;

    static Outcome run(long seed, int ticks, boolean doubleJump, Cheat cheat) {
        Random r = new Random(seed);
        MovementPredictorTest.Arena w = new MovementPredictorTest.Arena(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.trig = (int) Math.floorMod(seed, 3L);
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        client.flySpeed = 0.05F;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        ClientFlight flight = new ClientFlight();
        // Server: transaction i written at the start of server tick i. Client tick i answered up to acked(i).
        int delay = 1 + r.nextInt(4);
        long acked = -1;
        // Abilities the server sent and the client has not processed, in order: seq, flying, allow.
        java.util.ArrayDeque<long[]> pending = new java.util.ArrayDeque<>();
        long pendingSeq = -1;
        boolean never = cheat == Cheat.FLY_C13;
        boolean clientAllow = !never;
        boolean serverAllow = !never;
        flight.server(-1, never ? 0 : 4, 0.05F);
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean prevJump = false;
        boolean sneak = false;
        float yaw = 0;
        boolean sprint = false;
        Outcome out = new Outcome();
        for (int i = 0; i < ticks; i++) {
            // Lag: the answered transaction moves on with jitter, never back.
            if (r.nextInt(40) == 0) {
                delay = 1 + r.nextInt(5);
            }
            acked = Math.max(acked, i - delay);
            while (!pending.isEmpty() && (acked > pending.peek()[0]
                    || (acked == pending.peek()[0] && r.nextBoolean()))) {
                // NetHandlerPlayClient.handlePlayerAbilities
                long[] p = pending.poll();
                if (cheat != Cheat.IGNORE_STOP || p[1] == 1) {
                    client.flying = p[1] == 1;
                }
                clientAllow = p[2] == 1;
            }
            pendingSeq = pending.isEmpty() ? -1 : pending.peekLast()[0];
            if (r.nextInt(8) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
            }
            prevJump = jump;
            if (r.nextInt(6) == 0) {
                jump = r.nextInt(2) == 0;
            }
            if (r.nextInt(20) == 0) {
                sneak = !sneak;
            }
            yaw += (float) (r.nextGaussian() * 10.0);
            boolean wall = client.collidedHorizontally;
            sprint = forward > 0 && !sneak && !wall && r.nextInt(15) != 0;
            // EntityPlayerSP.onLivingUpdate: a fresh press of jump with allowFlying toggles the flight (the double tap
            // is taken as any fresh press here, a superset of what a hand can do).
            boolean c13 = false;
            if (clientAllow && jump && !prevJump && r.nextInt(3) == 0) {
                client.flying = !client.flying;
                flight.client(client.flying ? 6 : 4, acked);
                c13 = true;
            }
            if (cheat == Cheat.FLY_NO_PACKET && !client.onGround && !client.flying) {
                client.flying = true;
            }
            if (cheat == Cheat.FLY_C13 && !client.onGround && !client.flying && client.motionY < 0.0D) {
                client.flying = true;
                flight.client(6, acked);
                c13 = true;
            }
            client.yaw = yaw;
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.sneaking = sneak;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.jumpTicks = 0;
            boolean flew = client.flying;
            if (flew) {
                out.flyingTicks++;
            }
            double bx = client.x;
            double bz = client.z;
            client.tick(w, forward, strafe, jump, false);
            if (flew && cheat == Cheat.FLY_SPEED) {
                client.x = bx + (client.x - bx) * 1.4;
                client.z = bz + (client.z - bz) * 1.4;
            }
            if (flew && cheat == Cheat.FLY_UP && jump) {
                client.y += 0.25;
            }
            if (client.onGround && client.flying) {
                // Landing stops the flight after the move.
                client.flying = false;
                flight.client(4, acked);
                c13 = true;
            }
            // Server side of the C13: the double-jump plugin cancels the flight and takes the permission.
            if (doubleJump && c13 && client.flying) {
                pending.add(new long[]{i, 0, 0});
                serverAllow = false;
                flight.server(i, 0, 0.05F);
            } else if (doubleJump && !serverAllow && client.onGround && pending.isEmpty() && r.nextInt(3) == 0) {
                pending.add(new long[]{i, 0, 1});
                serverAllow = true;
                flight.server(i, 4, 0.05F);
            }
            flight.tick(acked);
            sinceSent++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            boolean exact = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
            if (exact) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                sinceSent = 0;
            }
            t.unknown = false;
            t.reset = false;
            t.noJudge = client.uncertain;
            t.velocity = 0;
            t.exact = exact;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = yaw;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            t.sneaking = sneak;
            t.itemUse = 0;
            t.attacks = 0;
            t.fly = flight.mask();
            t.flySpeed = flight.speed();
            if (DEBUG_SEED == seed && i >= DEBUG_FROM) {
                System.out.printf("ev %d acked=%d pending=%d c13=%b flew=%b mask=%d allow=%b%n", i, acked, pendingSeq,
                        c13, flew, t.fly, clientAllow);
            }
            if (cheat == Cheat.NONE && DEBUG_SEED != seed) {
                assertTrue((t.fly & (flew ? ClientFlight.FLYING : ClientFlight.WALKING)) != 0,
                        "seed " + seed + " tick " + i + ": the mask must hold what the client did");
            }
            predictor.tick(w, t);
            if (DEBUG_SEED == seed && i >= DEBUG_FROM && i <= DEBUG_FROM + 40) {
                System.out.printf("dbg %d flew=%b mask=%d pos=%.5f %.5f %.5f m=%.5f %.5f %.5f g=%b keys=%d/%d j=%b sn=%b "
                        + "sp=%b exact=%b judged=%b off=%.6f tol=%.6f bumped=%b web=%b water=%b%n", i, flew, t.fly,
                        client.x, client.y, client.z, client.motionX, client.motionY, client.motionZ, client.onGround,
                        forward, strafe, jump, sneak, sprint, exact, predictor.judged(), predictor.offset(),
                        predictor.tolerance(), client.bumped, client.inWeb, client.inWater);
                System.out.printf("    ceil=%b pred %.5f %.5f %.5f pm=%.5f %.5f %.5f%n", client.touchesCeiling(w), predictor.predictedX(),
                        predictor.predictedY(), predictor.predictedZ(), predictor.predictedMotionX(),
                        predictor.predictedMotionY(), predictor.predictedMotionZ());
            }
            if (predictor.judged()) {
                out.judged++;
                if (flew) {
                    out.flyingJudged++;
                }
                if (cheat == Cheat.NONE && predictor.strict() && exact) {
                    if (!flew && clientAllow) {
                        out.allowedWalking++;
                    }
                    boolean ground = com.rajozost.anticheat.core.check.prediction.PredictionChecks.groundSpoof(
                            predictor, t, 0.0D) != com.rajozost.anticheat.core.check.prediction.PredictionChecks.GROUND_OK;
                    if (ground || predictor.omniSprint() || predictor.wallSprint()) {
                        out.derived++;
                        System.out.println("legit flight tick flagged: dj " + doubleJump + " seed " + seed + " tick " + i
                                + " ground " + ground + " omni " + predictor.omniSprint() + " wall "
                                + predictor.wallSprint() + " flew " + flew);
                    }
                }
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                    if (cheat == Cheat.NONE) {
                        System.out.println("legit flight tick failed: dj " + doubleJump + " seed " + seed + " tick " + i + " offset "
                                + predictor.offset() + " flew " + flew + " mask " + t.fly);
                    }
                } else {
                    out.maxLegit = Math.max(out.maxLegit, predictor.offset());
                }
            }
        }
        return out;
    }

    @Test
    void legitFlightIsAlwaysExplained() {
        long judged = 0;
        long flying = 0;
        long walking = 0;
        for (int dj = 0; dj < 2; dj++) {
            for (long seed = 1; seed <= 40; seed++) {
                Outcome o = run(seed, 3000, dj == 1, Cheat.NONE);
                assertEquals(0, o.failed, "seed " + seed + " double jump " + (dj == 1));
                // GroundSpoofA/B, SprintA and SprintB judge while flight is allowed and while flying (2026-12-17).
                assertEquals(0, o.derived, "seed " + seed + " double jump " + (dj == 1));
                judged += o.judged;
                flying += o.flyingJudged;
                walking += o.allowedWalking;
            }
        }
        System.out.println("legit flight: judged " + judged + ", flying " + flying + ", walking allowed " + walking);
        assertTrue(flying > 10_000, "flying ticks judged: " + flying);
        assertTrue(walking > 10_000, "walking ticks with flight allowed judged: " + walking);
    }

    @Test
    void debug() {
        String d = System.getProperty("sim.debug");
        if (d == null) {
            return;
        }
        String[] a = d.split(",");
        DEBUG_SEED = Long.parseLong(a[0]);
        DEBUG_FROM = Integer.parseInt(a[1]);
        run(DEBUG_SEED, DEBUG_FROM + 41, a[2].equals("1"), Cheat.NONE);
    }

    @Test
    void flightCheatsAreSeen() {
        for (Cheat cheat : new Cheat[]{Cheat.FLY_NO_PACKET, Cheat.FLY_SPEED, Cheat.IGNORE_STOP, Cheat.FLY_UP,
                Cheat.FLY_C13}) {
            long failed = 0;
            long flyingTicks = 0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, cheat == Cheat.IGNORE_STOP || cheat == Cheat.FLY_NO_PACKET, cheat);
                failed += o.failed;
                flyingTicks += o.flyingTicks;
            }
            System.out.println(cheat + ": " + failed + " failed of " + flyingTicks + " flying ticks");
            assertTrue(failed > 100, cheat + " failed " + failed);
        }
    }
}
