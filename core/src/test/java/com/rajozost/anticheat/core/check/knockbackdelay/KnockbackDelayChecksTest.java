package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
 * KnockbackDelay against a small wire model: the server writes a transaction every 50 ms and one right after each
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
        /** How long before the knockback that transaction is written. */
        long flushMs = 1;
        /**
         * As a 1.8.9 client: packets run at the start of a frame and their answers go out before that frame's flyings
         * (client reference P1), so after a freeze the answer arrives first. Off: the flyings arrive first (the order
         * this simulation had before 2026-12-21, under which a freeze ending with the answer was always seen).
         */
        boolean answersFirst = true;
        /** The client's protocol: 1.9+ skips the flying packets of idle ticks. */
        int protocol = Protocols.V1_8;
        /** A 1.9+ client stands still in [a, b) (client time): it ticks and answers, but sends no flying packet. */
        final List<long[]> idle = new ArrayList<>();
        /** ViaVersion's idle packet (proxy): a status-only flying packet every 50 ms of its own clock while idle. */
        boolean filler;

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
                if (release(idle, client) == client) {
                    events.add(new long[]{client + upMs, order++, 0, 0});
                }
            }
            if (filler) {
                for (long[] span : idle) {
                    // ViaVersion's clock (offset 37 ms) from a tick after the last packet it saw.
                    for (long u = span[0] + upMs + 50 + Math.floorMod(37 - (span[0] + upMs + 50), 50L);
                         u < span[1] + upMs; u += 50) {
                        events.add(new long[]{u, order++, 4, 0});
                    }
                }
            }
            List<long[]> written = new ArrayList<>();
            for (long s = 0; s < durationMs; s += 50) {
                written.add(new long[]{s, 0});
            }
            for (long k : knockbacks) {
                written.add(new long[]{k, 1});
                if (sameFlush) {
                    written.add(new long[]{k - flushMs, 0});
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
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, SELF);
            if (protocol != Protocols.V1_8) {
                ctx.clientVersion(0L, protocol);
            }
            for (long[] e : events) {
                long nanos = e[0] * MS;
                switch ((int) e[2]) {
                    case 0:
                        ctx.clientFlying(nanos, true, 0, 70, 0, true, 0, 0, false);
                        break;
                    case 4:
                        ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, false);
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
            assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_B) > 0, delay + " ms: " + checks.slowed() + " held of " + checks.judged());
            assertTrue(checks.slowed() >= checks.judged() - 1, "every knockback held at " + delay + " ms");
        }
    }

    @Test
    void shortHoldsFailKnockbackDelayB() {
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
        assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_B) > 0, failures.toString());
    }

    /** Jitter that holds one pair of answers in 20 or 12, knockbacks as often as the others: 3 of 10 come by chance (#441). */
    @Test
    void holdsAsFrequentOnOtherAnswersAreNotConfirmed() {
        int failed = 0;
        for (int seed = 0; seed < 40; seed++) {
            int oneIn = seed < 20 ? 20 : 12;
            Random rnd = new Random(seed);
            Wire w = new Wire(40, 40);
            knockbacks(w, 300_000, rnd);
            for (long t = 0; t < 300_000; t += 50) {
                if (rnd.nextInt(oneIn) == 0) {
                    w.inboundHolds.add(new long[]{t + w.downMs, t + w.downMs + 45});
                }
            }
            for (long k : w.knockbacks) {
                if (rnd.nextInt(oneIn) == 0) {
                    w.inboundHolds.add(new long[]{k + w.downMs, k + w.downMs + 45});
                }
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(300_000, failures);
            assertEquals(0, checks.violations(CheckType.KNOCKBACK_DELAY_B), "seed " + seed + ": " + failures);
            failed += checks.failures(CheckType.KNOCKBACK_DELAY_B);
        }
        assertTrue(failed <= 2, failed + " single failures");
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
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_B), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_C), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_E), "seed " + seed + ": " + failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
        }
    }

    /** A {@link MovementSimulation} duel (a hit every 14-25 ticks, a transaction right before and after each S12). */
    private static KnockbackDelayChecks duel(long seed, int ticks, Consumer<MovementSimulation> tweak) {
        return duel(seed, ticks, Protocols.V1_8, tweak);
    }

    private static KnockbackDelayChecks duel(long seed, int ticks, int protocol, Consumer<MovementSimulation> tweak) {
        return duel(new PlayerContext(new UUID(0, seed), "sim"), seed, ticks, protocol, tweak);
    }

    private static KnockbackDelayChecks duel(PlayerContext ctx, long seed, int ticks, int protocol,
                                             Consumer<MovementSimulation> tweak) {
        if (protocol != Protocols.V1_8) {
            ctx.clientVersion(0L, protocol);
        }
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
                        + " seed " + seed + ": " + checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count() + " late of " + checks.lateJudged() + ", 10^"
                        + checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog + ", reference " + checks.share(CheckType.KNOCKBACK_DELAY_D).rate());
            }
        }
    }

    /**
     * Packet fuzzer seed 16: three frame hitches that happen to land in knockback windows, while the references of the
     * same fight saw none. Overlapping reference windows (one per answer, nine of ten ticks shared) are no more than
     * one window in ten as evidence that the connection never hitches.
     */
    @ParameterizedTest(name = "{0} ms")
    @ValueSource(ints = {80, 300})
    void aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD(int ms) {
        for (int seed = 0; seed < 10; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(140, 140);
            w.sameFlush = true;
            // A knockback every 2-3 s (the references lie between them), for a minute.
            for (long t = 5_000; t < 60_000; t += 2_000 + rnd.nextInt(1_000)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            // A hitch a few ticks after the 6th, 7th and 8th knockback, once the references count.
            for (int n : new int[]{5, 6, 7}) {
                long start = w.knockbacks.get(n) + w.downMs + 120 + rnd.nextInt(200);
                w.hitches.add(new long[]{start, start + ms + rnd.nextInt(ms / 4)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(62_000, failures);
            assertTrue(ms > 100 || checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count() >= 1, "seed " + seed + ": " + checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count() + " late of "
                    + checks.lateJudged());
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog > -5.0D, "seed " + seed + ": 10^" + checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog);
        }
    }

    /**
     * Packet fuzzer, kits: the frame rate drops to 10-14 fps for the ten seconds of a combo, while the references are from
     * calmer seconds. The ticks before each knockback are as late as those after it.
     */
    @Test
    void aLowFrameRateInACombo() {
        for (int seed = 0; seed < 20; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(30, 30);
            w.sameFlush = true;
            for (long t = 5_000; t < 40_000; t += 2_000 + rnd.nextInt(1_000)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            for (long t = 41_000; t < 51_000; t += 600 + rnd.nextInt(100)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            long frame = 72 + seed;
            for (long t = 40_500; t < 51_500; t += frame) {
                w.hitches.add(new long[]{t, t + frame});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(55_000, failures);
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog < -6.0D, "seed " + seed + ": 10^"
                    + checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
        }
    }

    /**
     * Packet fuzzer, kits: 6-9 fps in every fight after a calm first one. Each frame is so long that the client falls silent
     * in it, before a knockback as after it.
     */
    @Test
    void framesAsLongAsASilenceDoNotFailKnockbackDelayD() {
        for (int seed = 0; seed < 20; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(30, 30);
            w.sameFlush = true;
            for (long t = 5_000; t < 40_000; t += 2_000 + rnd.nextInt(1_000)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            long frame = 112 + 3 * seed;
            for (long t = 40_500; t < 71_500; t += frame) {
                w.hitches.add(new long[]{t, t + frame});
            }
            for (long t = 41_000; t < 71_000; t += 600 + rnd.nextInt(300)) {
                w.knockbacks.add(t + 1 + rnd.nextInt(48));
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(75_000, failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
        }
    }

    /**
     * A PC that stands still for 250-450 ms at any moment, ten times a minute: a knockback comes in the frozen frame as
     * often as the frame is long, while only one tick in it begins a reference. And a fight has few of them.
     */
    @Test
    void freezesAtAnyTimeDoNotFailKnockbackDelayD() {
        int judged = 0;
        for (int seed = 0; seed < 100; seed++) {
            Random rnd = new Random(seed * 7919L + 17L);
            Wire w = new Wire(30, 30);
            w.sameFlush = true;
            for (long t = 5_000; t < 298_000; t += 700 + rnd.nextInt(600)) {
                if (t % 45_000 < 30_000) {
                    w.knockbacks.add(t + 1 + rnd.nextInt(48));
                }
            }
            for (long t = 1_000; t < 300_000; t += 1_000 + (long) (-5_000.0D * Math.log(1.0D - rnd.nextDouble()))) {
                w.hitches.add(new long[]{t, t + 250 + rnd.nextInt(200)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(300_000, failures);
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + failures);
            judged += checks.lateJudged() > 50 ? 1 : 0;
        }
        assertTrue(judged > 90, judged + " of 100 judged");
    }

    /** Everything held for 150 ms from a moment after the knockback on: silent as a freeze, but only when it is hit. */
    @Test
    void silenceAfterTheKnockbackFailsKnockbackDelayD() {
        for (int seed = 0; seed < 10; seed++) {
            Random rnd = new Random(seed);
            Wire w = new Wire(30, 30);
            w.sameFlush = true;
            for (long t = 5_000; t < 178_000; t += 2_000 + rnd.nextInt(1_000)) {
                long at = t + 1 + rnd.nextInt(48);
                w.knockbacks.add(at);
                if (rnd.nextInt(4) > 0) {
                    w.hitches.add(new long[]{at + w.downMs + 20, at + w.downMs + 170});
                }
            }
            KnockbackDelayChecks checks = w.run(180_000, new ArrayList<>());
            assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_D) > 0, "seed " + seed);
        }
    }

    @Test
    void legitDuelsDoNotFailKnockbackDelayD() {
        for (long seed = 1; seed <= 20; seed++) {
            KnockbackDelayChecks checks = duel(seed, 6_000, sim -> { });
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count()
                    + " late of " + checks.lateJudged() + ", reference " + checks.share(CheckType.KNOCKBACK_DELAY_D).rate());
            assertTrue(checks.lateJudged() > 50, "seed " + seed + ": " + checks.lateJudged() + " judged");
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog > -4.0D, "seed " + seed + ": 10^" + checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog);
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
                        + ": " + checks.slowed() + " held of " + checks.judged());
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
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_C).lowestLog > -3.0D, "seed " + seed + ": 10^" + checks.share(CheckType.KNOCKBACK_DELAY_C).lowestLog);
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
                        + checks.share(CheckType.KNOCKBACK_DELAY_E).knockbacks.count() + " frozen of " + checks.judged() + ", 10^" + checks.share(CheckType.KNOCKBACK_DELAY_E).lowestLog);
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
        assertTrue(checks.violations(CheckType.KNOCKBACK_DELAY_B) > 0, checks.slowed() + " held of " + checks.judged());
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
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_B), "seed " + seed + ": " + failures);
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_E).lowestLog > -3.0D, "seed " + seed + ": 10^" + checks.share(CheckType.KNOCKBACK_DELAY_E).lowestLog);
        }
    }

    /**
     * Packet fuzzer, kits: a PC at 20 fps, whose frames begin in step with the server's ticks. The transactions around a
     * knockback are written some ms apart, and a frame begins between them every time.
     */
    @Test
    void aFrameBetweenTheTwoTransactionsIsNotAHold() {
        for (long flush = 4; flush <= 12; flush += 2) {
            Wire w = new Wire(30, 30);
            w.sameFlush = true;
            w.flushMs = flush;
            for (long t = 10; t < 60_000; t += 50) {
                w.hitches.add(new long[]{t, t + 50});
            }
            for (long t = 5_000; t < 60_000; t += 700) {
                w.knockbacks.add(t + 32);
            }
            List<String> failures = new ArrayList<>();
            w.run(60_000, failures);
            assertEquals(0, failures.size(), flush + " ms apart: " + failures);
        }
    }

    @Test
    void cleanConnectionPasses() {
        Random rnd = new Random(9);
        Wire w = new Wire(15, 15);
        knockbacks(w, 30_000, rnd);
        List<String> failures = new ArrayList<>();
        KnockbackDelayChecks checks = w.run(30_000, failures);
        assertEquals(0, checks.slowed());
        assertEquals(0, checks.slowed());
        assertEquals(0, checks.share(CheckType.KNOCKBACK_DELAY_C).knockbacks.count());
        assertTrue(checks.judged() > 30);
    }

    /**
     * A 1.9+ client (ViaVersion) sends nothing in the ticks it stands still: a bad connection, frame hitches and idle
     * spans between the knockbacks fail nothing, with ViaVersion's idle packets (proxy) or without.
     */
    @ParameterizedTest(name = "protocol {0}, idle packets {1}")
    @CsvSource({"340,false", "340,true", "763,false", "763,true"})
    void idleSpansOfAOneNineClientDoNotFail(int protocol, boolean filler) {
        for (int seed = 0; seed < 10; seed++) {
            Random rnd = new Random(300 + seed);
            Wire w = new Wire(40, 40);
            w.sameFlush = true;
            w.protocol = protocol;
            w.filler = filler;
            knockbacks(w, 300_000, rnd);
            w.idle.add(new long[]{500, 4_500});
            for (long k : w.knockbacks) {
                if (rnd.nextDouble() < 0.4D) {
                    // Flown off with the knockback, then standing still until the next one.
                    w.idle.add(new long[]{k + 250 + rnd.nextInt(100), k + 640});
                }
            }
            for (long t = rnd.nextInt(2_000); t < 300_000; t += 1_000 + rnd.nextInt(4_000)) {
                w.hitches.add(new long[]{t, t + 100 + rnd.nextInt(400)});
            }
            for (long t = rnd.nextInt(5_000); t < 300_000; t += 2_000 + rnd.nextInt(10_000)) {
                w.inboundHolds.add(new long[]{t, t + 60 + rnd.nextInt(600)});
            }
            List<String> failures = new ArrayList<>();
            KnockbackDelayChecks checks = w.run(300_000, failures);
            assertTrue(failures.isEmpty(), "seed " + seed + ": " + failures);
            assertTrue(checks.judged() > 300, "seed " + seed + ": " + checks.judged() + " judged");
        }
    }

    /**
     * A 1.9+ client that holds its packets from the knockback on: flown off by earlier hits and walking, it keeps
     * sending its ticks (A, as on 1.8.9); standing still through the hold, it sends none (E).
     */
    @ParameterizedTest(name = "protocol {0}, idle packets {1}")
    @CsvSource({"340,false", "340,true", "763,false", "763,true"})
    void heldKnockbacksOfAOneNineClientAreConfirmed(int protocol, boolean filler) {
        for (long delay : new long[]{100, 250, 600}) {
            for (boolean still : new boolean[]{false, true}) {
                Random rnd = new Random(delay);
                Wire w = new Wire(30, 30);
                w.sameFlush = true;
                w.protocol = protocol;
                w.filler = filler;
                knockbacks(w, 60_000, rnd);
                w.idle.add(new long[]{500, 4_500});
                for (long k : w.knockbacks) {
                    long arrive = k + w.downMs;
                    w.inboundHolds.add(new long[]{arrive, arrive + delay});
                    if (still) {
                        w.idle.add(new long[]{arrive - 100, arrive + delay});
                    }
                }
                List<String> failures = new ArrayList<>();
                KnockbackDelayChecks checks = w.run(60_000, failures);
                CheckType check = still ? CheckType.KNOCKBACK_DELAY_E : CheckType.KNOCKBACK_DELAY_B;
                assertTrue(checks.violations(check) > 0, delay + " ms, still " + still + ": " + checks.slowed()
                        + " held, " + checks.share(CheckType.KNOCKBACK_DELAY_E).knockbacks.count() + " frozen of " + checks.judged());
            }
        }
    }

    /**
     * KnockbackDelayD on a 1.9+ client: the knockback's flight proves the ticks after it by their moves, so a slowed
     * timer fails once the fight's own jumps have given the reference windows ({@code LATE_MIN_REFS}). The movement here
     * is 1.8.9's, which clears the motion at a jump's top and so proves fewer jumps than a 1.9+ client's would.
     */
    @ParameterizedTest(name = "protocol {0}")
    @ValueSource(ints = {340, 763})
    void ticksSlowedAfterTheKnockbackFailKnockbackDelayDOnAOneNineClient(int protocol) {
        double[][] settings = {{0.73D, 5, 1.45D}, {0.8D, 2, 1.3D}, {0.9D, 2, 1.2D}};
        for (double[] x : settings) {
            int caught = 0;
            for (long seed = 1; seed <= 3; seed++) {
                KnockbackDelayChecks checks = duel(seed, ONE_NINE_DUEL_TICKS, protocol, sim -> {
                    sim.jumpNoise = 0.3D;
                    sim.kbTimerSpeed = x[0];
                    sim.kbTimerTicks = (int) x[1];
                    sim.kbTimerCatchUp = x[2];
                });
                System.out.printf("1.9+ D %d speed %.2f x %.0f seed %d: %d late of %d, 10^%.1f, reference %.3f of %.0f%n",
                        protocol, x[0], x[1], seed, checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count(), checks.lateJudged(), checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog,
                        checks.share(CheckType.KNOCKBACK_DELAY_D).rate(), checks.share(CheckType.KNOCKBACK_DELAY_D).references());
                if (checks.violations(CheckType.KNOCKBACK_DELAY_D) > 0) {
                    caught++;
                }
            }
            // A seed whose jumps gave fewer than LATE_MIN_REFS reference windows in twenty minutes judges nothing yet.
            assertTrue(caught >= 2, "speed " + x[0] + " x " + x[1] + ": caught in " + caught + " of 3");
        }
    }

    @ParameterizedTest(name = "protocol {0}")
    @ValueSource(ints = {340, 763})
    void legitDuelsOfAOneNineClientDoNotFailKnockbackDelayD(int protocol) {
        int judged = 0;
        for (long seed = 1; seed <= 10; seed++) {
            KnockbackDelayChecks checks = duel(seed, ONE_NINE_DUEL_TICKS, protocol, sim -> sim.jumpNoise = 0.3D);
            System.out.printf("1.9+ D %d legit seed %d: %d late of %d, 10^%.1f, reference %.3f of %.0f%n", protocol, seed,
                    checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count(), checks.lateJudged(), checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog, checks.share(CheckType.KNOCKBACK_DELAY_D).rate(),
                    checks.share(CheckType.KNOCKBACK_DELAY_D).references());
            assertEquals(0, checks.failures(CheckType.KNOCKBACK_DELAY_D), "seed " + seed + ": " + checks.share(CheckType.KNOCKBACK_DELAY_D).knockbacks.count()
                    + " late of " + checks.lateJudged() + ", reference " + checks.share(CheckType.KNOCKBACK_DELAY_D).rate());
            assertTrue(checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog > -4.0D, "seed " + seed + ": 10^" + checks.share(CheckType.KNOCKBACK_DELAY_D).lowestLog);
            judged += checks.lateJudged() > 0 ? 1 : 0;
        }
        assertTrue(judged >= 5, judged + " of 10 seeds judged");
    }

    /** A server that slows the game itself ({@code /tick rate}, 1.20.3+) says so: its slow ticks are nobody's. */
    @Test
    void ticksSlowedByTheServerAreNotJudged() {
        long[] judged = new long[2];
        for (int slowed = 0; slowed < 2; slowed++) {
            float rate = slowed == 0 ? 20.0F : 16.0F;
            PlayerContext ctx = new PlayerContext(new UUID(0, 1), "sim");
            KnockbackDelayChecks checks = duel(ctx, 1, ONE_NINE_DUEL_TICKS, Protocols.V1_20_3, sim -> {
                ctx.serverTickRate(0L, rate, false);
                sim.jumpNoise = 0.3D;
                sim.kbTimerSpeed = 0.8D;
                sim.kbTimerTicks = 2;
                sim.kbTimerCatchUp = 1.3D;
            });
            judged[slowed] = checks.lateJudged();
            assertEquals(slowed == 0, checks.violations(CheckType.KNOCKBACK_DELAY_D) > 0, "rate " + rate);
        }
        assertTrue(judged[0] > 0 && judged[1] == 0, judged[0] + " and " + judged[1] + " judged");
    }

    /** Twenty minutes of fighting: enough jumps for the reference windows of a 1.9+ client. */
    private static final int ONE_NINE_DUEL_TICKS = 24_000;
}
