package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import org.junit.jupiter.api.Test;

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
            events.sort(Comparator.<long[]>comparingLong(e -> e[0]).thenComparingLong(e -> e[1]));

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
        knockbacks(w, 40_000, rnd);
        for (long k : w.knockbacks) {
            // A frame hitch right when the knockback arrives delays answers and ticks alike.
            long arrive = k + w.downMs;
            w.hitches.add(new long[]{arrive, arrive + 250});
        }
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(40_000, failures);
        assertEquals(0, checks.failures(), failures.toString());
        assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_B), failures.toString());
        assertTrue(checks.judged() > 40);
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
