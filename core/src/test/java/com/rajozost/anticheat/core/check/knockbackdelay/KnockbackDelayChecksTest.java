package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KnockbackDelayA against a small wire model: the server writes a transaction every 50 ms and one right after each
 * knockback ({@code S12} for the player itself), the client ticks every 50 ms and answers each transaction when it
 * processes it. The client can hold every inbound packet from a knockback on (Knockback Delay), suffer inbound holds at
 * random times (a bad connection) or freeze entirely when hit (a frame hitch).
 */
class KnockbackDelayChecksTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 7;

    private static final class Wire {
        final long downMs;
        final long upMs;
        /** Inbound packets that reach the client in [a, b) are processed at b. */
        final List<long[]> inboundHolds = new ArrayList<>();
        /** The whole client stands still in [a, b): no ticks, no answers. */
        final List<long[]> hitches = new ArrayList<>();
        final List<Long> knockbacks = new ArrayList<>();
        /**
         * As the platform does: a transaction right before each knockback, in its flush (modelled 1 ms before it, so a
         * hold or hitch can start at the knockback itself). Off: the tick's transaction is the one before.
         */
        boolean sameFlush;
        /**
         * As a 1.8.9 client: packets run at the start of a frame and their answers go out before that frame's flyings
         * (client reference P1), so after a freeze the answer arrives first. Off: the flyings arrive first (the order
         * this simulation had before 2026-12-21, under which a freeze ending with the answer was always seen).
         */
        boolean answersFirst = true;

        Wire(long downMs, long upMs) {
            this.downMs = downMs;
            this.upMs = upMs;
        }

        static long release(List<long[]> windows, long t) {
            for (long[] w : windows) {
                if (t >= w[0] && t < w[1]) {
                    return w[1];
                }
            }
            return t;
        }

        KnockbackDelayChecks run(long durationMs, List<String> failures) {
            // {time ms, order, kind (0 flying, 1 answer, 2 server transaction, 3 velocity), id}
            List<long[]> events = new ArrayList<>();
            long order = 0;
            for (long t = 25; t < durationMs; t += 50) {
                long client = release(hitches, t);
                events.add(new long[]{client + upMs, order++, 0, 0});
            }
            List<long[]> written = new ArrayList<>();
            for (long s = 0; s < durationMs; s += 50) {
                written.add(new long[]{s, 0});
            }
            for (long k : knockbacks) {
                written.add(new long[]{k, 1});
                if (sameFlush) {
                    written.add(new long[]{k - 1, 0});
                }
            }
            written.sort(Comparator.comparingLong(w -> w[0] * 2 + w[1]));
            short id = -1;
            for (long[] w : written) {
                if (w[1] == 1) {
                    events.add(new long[]{w[0], order++, 3, 0});
                }
                // Transactions follow every knockback right away.
                events.add(new long[]{w[0], order++, 2, id});
                long processed = release(hitches, release(inboundHolds, w[0] + downMs));
                events.add(new long[]{processed + upMs, order++, 1, id});
                id--;
            }
            events.sort(Comparator.<long[]>comparingLong(e -> e[0])
                    .thenComparingLong(e -> answersFirst && e[2] == 1 ? 0 : 1).thenComparingLong(e -> e[1]));

            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            KnockbackDelayChecks checks = new KnockbackDelayChecks(CheckConfig::defaults, v -> failures.add(v.toString()));
            ctx.addMotionListener(checks);
            ctx.addTransactionListener(checks);
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0, SELF);
            for (long[] e : events) {
                long nanos = e[0] * MS;
                switch ((int) e[2]) {
                    case 0:
                        ctx.clientFlying(nanos, true, 0, 70, 0, true, 0, 0, false);
                        break;
                    case 1:
                        ctx.clientTransaction(nanos, 0, (short) e[3], true);
                        break;
                    case 2:
                        ctx.serverTransaction(nanos, 0, (short) e[3], false);
                        break;
                    default:
                        ctx.serverEntityVelocity(nanos, SELF, 3200, 3000, 0);
                        break;
                }
            }
            return checks;
        }
    }

    /** A knockback every 700 ms from 5 s on, at a random point within the server tick. */
    private static void knockbacks(Wire w, long durationMs, Random rnd) {
        for (long t = 5_000; t < durationMs - 1_000; t += 700) {
            w.knockbacks.add(t + 1 + rnd.nextInt(48));
        }
    }

    @Test
    void heldKnockbacksAreConfirmed() {
        for (long delay : new long[]{100, 250, 600}) {
            Random rnd = new Random(delay);
            Wire w = new Wire(20, 20);
            knockbacks(w, 40_000, rnd);
            for (long k : w.knockbacks) {
                long arrive = k + w.downMs;
                w.inboundHolds.add(new long[]{arrive, arrive + delay});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(40_000, failures);
            assertTrue(checks.violations() > 0, delay + " ms: " + checks.delayed() + " held of " + checks.judged());
            assertTrue(checks.delayed() >= checks.judged() - 1, "every knockback held at " + delay + " ms");
        }
    }

    @Test
    void shortHoldsFailOnlyKnockbackDelayB() {
        for (long delay : new long[]{12, 18}) {
            Random rnd = new Random(delay);
            Wire w = new Wire(20, 20);
            knockbacks(w, 40_000, rnd);
            for (long k : w.knockbacks) {
                long arrive = k + w.downMs;
                w.inboundHolds.add(new long[]{arrive, arrive + delay});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(40_000, failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_A), delay + " ms");
            assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_B) > 0,
                    delay + " ms: " + checks.slowed() + " slowed of " + checks.judged());
        }
    }

    @Test
    void halfTheKnockbacksHeldIsStillConfirmed() {
        Random rnd = new Random(3);
        Wire w = new Wire(30, 30);
        knockbacks(w, 60_000, rnd);
        for (long k : w.knockbacks) {
            if (rnd.nextBoolean()) {
                long arrive = k + w.downMs;
                w.inboundHolds.add(new long[]{arrive, arrive + 150});
            }
        }
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(60_000, failures);
        assertTrue(checks.violations() > 0, failures.toString());
    }

    @Test
    void randomInboundHoldsDoNotFail() {
        for (int seed = 0; seed < 20; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(40, 40);
            knockbacks(w, 120_000, rnd);
            // A bad connection: an inbound hold of 60-400 ms about every 2 s, at any time.
            for (long t = 0; t < 120_000; t += 500 + rnd.nextInt(3_000)) {
                w.inboundHolds.add(new long[]{t, t + 60 + rnd.nextInt(340)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(120_000, failures);
            assertEquals(0, checks.failures(), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_B), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_C), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_E), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
        }
    }

    /** A {@link MovementSimulation} duel (a hit every 14-25 ticks, a transaction right before and after each S12). */
    private static KnockbackDelayChecks duel(long seed, int ticks, Consumer<MovementSimulation> tweak) {
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        KnockbackDelayChecks checks = new KnockbackDelayChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(checks);
        MovementSimulation sim = new MovementSimulation(seed, ticks, MovementSimulation.Cheat.NONE, ctx);
        sim.hitMin = 14;
        sim.hitRange = 12;
        sim.bracketKnockback = true;
        tweak.accept(sim);
        sim.run();
        return checks;
    }

    @Test
    void ticksSlowedAfterTheKnockbackFailKnockbackDelayD() {
        // {speed, slow ticks, catch-up}: 92 ms stretched (TimerA's headroom, the old red-team hole), 25 ms, 11 ms.
        double[][] settings = {{0.73D, 5, 1.45D}, {0.8D, 2, 1.3D}, {0.9D, 2, 1.2D}};
        for (double[] x : settings) {
            for (long seed = 1; seed <= 5; seed++) {
                KnockbackDelayChecks checks = duel(seed, 6_000, sim -> {
                    sim.kbTimerSpeed = x[0];
                    sim.kbTimerTicks = (int) x[1];
                    sim.kbTimerCatchUp = x[2];
                });
                assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_D) > 0, "speed " + x[0] + " x " + x[1]
                        + " seed " + seed + ": " + checks.lateHeld() + " late of " + checks.lateJudged() + ", 10^"
                        + checks.lowestLateLog() + ", reference " + checks.lateBaseline());
            }
        }
    }

    /**
     * Packet fuzzer seed 16: three frame hitches that happen to land in knockback windows, while the references of the
     * same fight saw none. Overlapping reference windows (one per answer, nine of ten ticks shared) are no more than
     * one window in ten as evidence that the connection never hitches.
     */
    @Test
    void aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD() {
        for (int seed = 0; seed < 10; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(140, 140);
            w.sameFlush = true;
            // A knockback every 2-3 s (the references lie between them), for a minute.
            for (long t = 5_000; t < 60_000; t += 2_000 + rnd.nextInt(1_000)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            // A 300-450 ms hitch a few ticks after the 6th, 7th and 8th knockback, once the references count.
            for (int n : new int[]{5, 6, 7}) {
                long start = w.knockbacks.get(n) + w.downMs + 120 + rnd.nextInt(200);
                w.hitches.add(new long[]{start, start + 300 + rnd.nextInt(150)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(62_000, failures);
            assertTrue(checks.lateHeld() >= 3, "seed " + seed + ": " + checks.lateHeld() + " late of "
                    + checks.lateJudged());
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
            assertTrue(checks.lowestLateLog() > -5.0D, "seed " + seed + ": 10^" + checks.lowestLateLog());
        }
    }

    @Test
    void legitDuelsDoNotFailKnockbackDelayD() {
        for (long seed = 1; seed <= 20; seed++) {
            KnockbackDelayChecks checks = duel(seed, 6_000, sim -> { });
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + checks.lateHeld()
                    + " late of " + checks.lateJudged() + ", reference " + checks.lateBaseline());
            assertTrue(checks.lateJudged() > 50, "seed " + seed + ": " + checks.lateJudged() + " judged");
            assertTrue(checks.lowestLateLog() > -4.0D, "seed " + seed + ": 10^" + checks.lowestLateLog());
        }
    }

    @Test
    void rareLongHoldsFailKnockbackDelayC() {
        for (double chance : new double[]{0.04D, 0.08D}) {
            for (int seed = 0; seed < 10; seed++) {
                Random rnd = new Random(seed);
                Wire w = new Wire(30, 30);
                knockbacks(w, 300_000, rnd);
                for (long k : w.knockbacks) {
                    if (rnd.nextDouble() < chance) {
                        long arrive = k + w.downMs;
                        w.inboundHolds.add(new long[]{arrive, arrive + 1_000});
                    }
                }
                List<String> failures = new ArrayList<>();
                KnockbackDelayChecks checks = w.run(300_000, failures);
                assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_C) > 0, "chance " + chance + " seed " + seed
                        + ": " + checks.delayed() + " held of " + checks.judged());
            }
        }
    }

    @Test
    void lossyConnectionsDoNotFailKnockbackDelayC() {
        for (int seed = 0; seed < 20; seed++) {
            Random rnd = new Random(100 + seed);
            Wire w = new Wire(60, 60);
            knockbacks(w, 300_000, rnd);
            // Retransmissions: an inbound hold of 200-1,200 ms every 5-40 s, at any time, for 5 minutes.
            for (long t = rnd.nextInt(5_000); t < 300_000; t += 5_000 + rnd.nextInt(35_000)) {
                w.inboundHolds.add(new long[]{t, t + 200 + rnd.nextInt(1_000)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(300_000, failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_C), "seed " + seed + ": " + failures);
            assertTrue(checks.lowestLongLog() > -3.0D, "seed " + seed + ": 10^" + checks.lowestLongLog());
        }
    }

    @Test
    void frozenClientWhenHitDoesNotFail() {
        Random rnd = new Random(5);
        Wire w = new Wire(20, 20);
        w.sameFlush = true;
        knockbacks(w, 40_000, rnd);
        for (long k : w.knockbacks) {
            // A frame hitch right when the knockback arrives delays answers and ticks alike; the transaction before
            // the knockback is in the same flush, so in the same frame.
            long arrive = k - 1 + w.downMs;
            w.hitches.add(new long[]{arrive, arrive + 250});
        }
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(40_000, failures);
        assertEquals(0, checks.failures(), failures.toString());
        assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_B), failures.toString());
        assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_E), failures.toString());
        assertTrue(checks.judged() > 40);
    }

    /**
     * Review 2026-12-20: a hold behind stopped ticks was a knockback "not held" and took A's and B's decay off, so a
     * client that also froze its ticks for each hold passed every knockback. Such frozen holds now never pass, and
     * KnockbackDelayE judges them against the connection's own rate of them on its other answer pairs.
     */
    @ParameterizedTest(name = "answers first: {0}")
    @ValueSource(booleans = {true, false})
    void holdsBehindStoppedTicksFailKnockbackDelayE(boolean answersFirst) {
        // Answers first (2026-12-21): the freeze ends with the answer, before any flying shows it. It used to be
        // taken for a smooth hold, so these were never frozen ("0 frozen of 78").
        for (long delay : new long[]{150, 400}) {
            for (double share : new double[]{1.0D, 0.3D}) {
                Random rnd = new Random(delay);
                Wire w = new Wire(30, 30);
                w.sameFlush = true;
                w.answersFirst = answersFirst;
                knockbacks(w, 60_000, rnd);
                for (long k : w.knockbacks) {
                    if (rnd.nextDouble() < share) {
                        long arrive = k + w.downMs;
                        w.inboundHolds.add(new long[]{arrive, arrive + delay});
                        w.hitches.add(new long[]{arrive, arrive + delay});
                    }
                }
                List<String> failures = new ArrayList<>();
                KnockbackDelayChecks checks = w.run(60_000, failures);
                assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_E) > 0, delay + " ms on " + share + ": "
                        + checks.frozenHeld() + " frozen of " + checks.judged() + ", 10^" + checks.lowestFrozenLog());
            }
        }
    }

    @Test
    void frozenHoldsDoNotHideSmoothOnes() {
        // Every other knockback held with smooth ticks, the rest behind a freeze: A still confirms.
        Random rnd = new Random(8);
        Wire w = new Wire(30, 30);
        w.sameFlush = true;
        knockbacks(w, 60_000, rnd);
        boolean frozen = false;
        for (long k : w.knockbacks) {
            long arrive = k + w.downMs;
            w.inboundHolds.add(new long[]{arrive, arrive + 250});
            if (frozen) {
                w.hitches.add(new long[]{arrive, arrive + 250});
            }
            frozen = !frozen;
        }
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(60_000, failures);
        assertTrue(checks.violations() > 0, checks.delayed() + " held of " + checks.judged());
    }

    @Test
    void hitchesAtAnyTimeDoNotFailKnockbackDelayE() {
        for (int seed = 0; seed < 20; seed++) {
            Random rnd = new Random(200 + seed);
            Wire w = new Wire(40, 40);
            w.sameFlush = true;
            knockbacks(w, 300_000, rnd);
            // A low-end client: a frame hitch of 100-500 ms every 0.5-4 s, and lost answers now and then.
            for (long t = rnd.nextInt(2_000); t < 300_000; t += 500 + rnd.nextInt(3_500)) {
                w.hitches.add(new long[]{t, t + 100 + rnd.nextInt(400)});
            }
            for (long t = rnd.nextInt(5_000); t < 300_000; t += 2_000 + rnd.nextInt(10_000)) {
                w.inboundHolds.add(new long[]{t, t + 200 + rnd.nextInt(600)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(300_000, failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_E), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(), "seed " + seed + ": " + failures);
            assertTrue(checks.lowestFrozenLog() > -3.0D, "seed " + seed + ": 10^" + checks.lowestFrozenLog());
        }
    }

    @Test
    void cleanConnectionPasses() {
        Random rnd = new Random(9);
        Wire w = new Wire(15, 15);
        knockbacks(w, 30_000, rnd);
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(30_000, failures);
        assertEquals(0, checks.delayed());
        assertEquals(0, checks.slowed());
        assertEquals(0, checks.longHeld());
        assertTrue(checks.judged() > 30);
    }
}
