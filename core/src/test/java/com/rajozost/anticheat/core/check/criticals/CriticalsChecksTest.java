package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.VanillaTimer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CriticalsChecksTest {

    private static final long TICK = 50_000_000L;
    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final CriticalsChecks checks = new CriticalsChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private double x;
    private short txId = -1;

    CriticalsChecksTest() {
        ctx.addTickListener(checks);
    }

    private void flying(boolean hasPos, double y, boolean onGround) {
        nanos += TICK;
        ctx.clientFlying(nanos, hasPos, x, y, 0, false, 0, 0, onGround);
    }

    /** Walks along x on flat ground at y=64, sending every position (more than 0.03 per tick). */
    private void walk(int ticks) {
        for (int i = 0; i < ticks; i++) {
            x += 0.2D;
            flying(true, 64, true);
        }
    }

    private void attack() {
        ctx.clientSwing(nanos);
        ctx.clientAttack(nanos, TARGET);
    }

    /** A vanilla jump from y=64 on flat ground, attacking in the given air tick (or never with -1). */
    private void jump(int attackAt) {
        double y = 64;
        double motion = 0.42D;
        for (int i = 0; ; i++) {
            x += 0.2D;
            y += motion;
            motion = (motion - 0.08D) * 0.98D;
            boolean landed = y <= 64;
            if (i == attackAt) {
                attack();
            }
            flying(true, landed ? 64 : y, landed);
            if (landed) {
                return;
            }
        }
    }

    // ---- CriticalsC ----------------------------------------------------------------------------------------------

    @Test
    void timerCriticalsFailC() {
        Result slow = simulate(0.5D, 250, 7);
        assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0, slow.toString());
        Result mild = simulate(0.8D, 250, 8);
        assertTrue(mild.checks.violations(CheckType.CRITICALS_C) > 0, mild.toString());
    }

    @Test
    void vanillaTimerPassesC() {
        for (int seed = 0; seed < 10; seed++) {
            Result legit = simulate(1.0D, 0, seed);
            assertEquals(0, legit.checks.failures(CheckType.CRITICALS_C), legit.toString());
            assertTrue(legit.checks.airPhases() > 20, legit.toString());
        }
    }

    /** Ticks wait for the client's next frame: at 46 ms a frame half the falls of a held jump key take one more. */
    @Test
    void lowFrameRatesPassC() {
        for (double fps : new double[]{12, 18, 21.6D, 22, 23, 25.5D, 28, 30, 33, 36, 45, 52, 60, 75}) {
            for (int seed = 0; seed < 8; seed++) {
                Result legit = simulate(1.0D, 0, seed, fps * (0.98D + 0.005D * seed), seed % 2 == 0 ? 1 : 8,
                        seed % 4 != 0);
                assertEquals(0, legit.checks.failures(CheckType.CRITICALS_C), fps + " fps: " + legit);
                assertTrue(legit.checks.airPhases() > 20, legit.toString());
            }
        }
    }

    /** A computer below the frame limit's 10 fps runs two to four ticks a frame (packet fuzzer, kits seed 12002721). */
    @Test
    void slowestComputersPassC() {
        for (double fps = 5.0D; fps < 10.0D; fps += 0.4D) {
            for (int jitter : new int[]{1, 8}) {
                for (int seed = 0; seed < 8; seed++) {
                    Result legit = simulate(1.0D, 0, seed, fps, jitter, seed % 4 != 0);
                    assertEquals(0, legit.checks.violations(CheckType.CRITICALS_C),
                            fps + " fps, jitter " + jitter + ": " + legit);
                }
            }
            // A slow timer later than such a frame still fails.
            Result slow = simulate(0.6D, 250, 3, fps, 1, true);
            assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0, fps + " fps: " + slow);
        }
    }

    /** A shaky line blurs the frames in the tick intervals (packet fuzzer seed 5000404: 32 fps). */
    @Test
    void lowFrameRatesOnAShakyLinePassC() {
        for (double fps : new double[]{12, 18, 22, 25, 28, 30, 32, 34, 36, 40, 45, 52, 60, 75, 144}) {
            for (int jitter : new int[]{12, 18, 25}) {
                int failed = 0;
                for (int seed = 1; seed <= 20; seed++) {
                    Result legit = simulate(1.0D, 0, seed, fps * (0.98D + 0.002D * seed), jitter, true);
                    assertEquals(0, legit.checks.violations(CheckType.CRITICALS_C),
                            fps + " fps, jitter " + jitter + ": " + legit);
                    failed += legit.checks.failures(CheckType.CRITICALS_C) > 0 ? 1 : 0;
                }
                assertTrue(failed <= 1, failed + " of 20 failed at " + fps + " fps, jitter " + jitter);
                // A slow timer is still later than a frame.
                Result slow = simulate(0.8D, 250, 3, fps, jitter, true);
                assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0,
                        fps + " fps, jitter " + jitter + ": " + slow);
            }
        }
    }

    /** After a freeze of over 1 s vanilla's own timer runs up to 20 % slow and recovers by a fifth per second. */
    @Test
    void fightsAfterAFreezePassC() {
        for (long freeze : new long[]{1_050, 2_000, 4_400, 30_000}) {
            for (int jitter : new int[]{1, 15, 30}) {
                int failed = 0;
                for (int seed = 1; seed <= 40; seed++) {
                    double fps = new double[]{30, 60, 144, 240}[seed % 4];
                    Result legit = simulate(1.0D, 0, seed, fps, jitter, seed % 3 != 0, 1.0D, 1.0D, freeze);
                    String run = freeze + " ms freezes, " + fps + " fps, jitter " + jitter + ": " + legit;
                    assertEquals(0, legit.checks.violations(CheckType.CRITICALS_C), run);
                    failed += legit.checks.failures(CheckType.CRITICALS_C) > 0 ? 1 : 0;
                    Result slow = simulate(0.8D, 250, seed, fps, jitter, seed % 3 != 0, 1.0D, 1.0D, freeze);
                    assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0, "0.8x, " + run + " and " + slow);
                }
                assertTrue(failed <= 1, failed + " of 40 failed after freezes of " + freeze + " ms, jitter " + jitter);
            }
        }
    }

    @Test
    void slowTimersFailCAtEveryFrameRate() {
        for (double fps : new double[]{20, 22, 25.5D, 28, 30, 33, 36, 45, 52, 60, 75, 144}) {
            for (int jitter : new int[]{1, 8}) {
                Result slow = simulate(0.8D, 250, 3, fps, jitter, true);
                assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0, fps + " fps: " + slow);
                if (fps >= 60) {
                    Result mild = simulate(0.95D, 250, 3, fps, jitter, true);
                    assertTrue(mild.checks.violations(CheckType.CRITICALS_C) > 0, fps + " fps: " + mild);
                }
            }
        }
    }

    /** Jitter times every fall wrong by up to a fifth: by chance the median of ten passes the margin (#489). */
    @Test
    void jitteryLinesPassC() {
        for (int jitter : new int[]{30, 60, 100}) {
            int failed = 0;
            for (int seed = 1; seed <= 100; seed++) {
                Result legit = simulate(1.0D, 0, seed, seed % 2 == 0 ? 60 : 144, jitter, true);
                assertEquals(0, legit.checks.violations(CheckType.CRITICALS_C), "jitter " + jitter + ": " + legit);
                failed += legit.checks.failures(CheckType.CRITICALS_C) > 0 ? 1 : 0;
            }
            // A single failure for ten falls the noise explains is allowed; it never confirms alone.
            assertTrue(failed <= jitter / 5, failed + " of 100 failed with jitter " + jitter);
        }
    }

    /** What the line's noise hides is a slowdown of its own size, not one of every fall or of most of them. */
    @Test
    void slowTimersOnAJitteryLineFailC() {
        for (int seed = 1; seed <= 20; seed++) {
            for (double speed : new double[]{0.8D, 0.9D}) {
                Result slow = simulate(speed, 250, seed, 144, 60, true);
                assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0, speed + ": " + slow);
            }
            Result most = simulate(0.8D, 250, seed, 144, 60, true, 0.6D);
            assertTrue(most.checks.violations(CheckType.CRITICALS_C) > 0, "60 % of the falls: " + most);
        }
    }

    /** A timer that slows three falls of four and catches up in the fourth writes the line's noise itself. */
    @Test
    void slowTimersThatCatchUpInAFallFailC() {
        double[][] timers = {{0.7D, 1.6D}, {0.8D, 1.3D}, {0.9D, 1.15D}};
        for (int jitter : new int[]{1, 15}) {
            for (double[] timer : timers) {
                for (int seed = 1; seed <= 40; seed++) {
                    Result slow = simulate(timer[0], 250, seed, 144, jitter, true, 0.75D, timer[1]);
                    assertTrue(slow.checks.violations(CheckType.CRITICALS_C) > 0,
                            timer[0] + " and " + timer[1] + ", jitter " + jitter + ": " + slow);
                }
            }
        }
    }

    // ---- CriticalsD ----------------------------------------------------------------------------------------------

    @Test
    void lagCriticalsFailD() {
        for (long delay : new long[]{100, 200, 300}) {
            CriticalsChecks flyingsOnly = lagFight(delay, false, 0.0D, 0.0D, 1, 1.0D);
            assertTrue(flyingsOnly.violations(CheckType.CRITICALS_D) > 0, "flyings held " + delay);
            CriticalsChecks everything = lagFight(delay, true, 0.0D, 0.0D, 2, 1.0D);
            assertTrue(everything.violations(CheckType.CRITICALS_D) > 0, "all held " + delay);
        }
    }

    @Test
    void lagCriticalsOnHalfTheFallsFailD() {
        // The way up is no critical: it is measured with the ground, so it does not water the held falls down.
        for (long delay : new long[]{100, 200, 300}) {
            int confirmed = 0;
            for (int seed = 0; seed < 20; seed++) {
                confirmed += lagFight(delay, delay > 100, 0.0D, 0.0D, seed, 0.5D)
                        .violations(CheckType.CRITICALS_D) > 0 ? 1 : 0;
            }
            assertTrue(confirmed >= 18, "held " + delay + ": " + confirmed + " of 20");
        }
    }

    @Test
    void packetLossPassesD() {
        for (int seed = 0; seed < 10; seed++) {
            CriticalsChecks lossy = lagFight(0, false, 0.08D, 0.0D, seed, 1.0D);
            assertEquals(0, lossy.failures(CheckType.CRITICALS_D), "seed " + seed);
            // Losses that hit the segment behind the attack.
            CriticalsChecks split = lagFight(0, false, 0.02D, 0.04D, seed, 1.0D);
            assertEquals(0, split.violations(CheckType.CRITICALS_D), "split, seed " + seed);
        }
    }

    /**
     * Jump-and-hit fight on a 20 ms connection. Frames every 10 ms answer the transactions that arrived, then run the
     * ticks that are due; attacks come right before their tick's flying packet. With {@code holdMs > 0}, a
     * {@code share} of the falls holds the flying packets (and with {@code holdAll} the answers too) for that long from
     * the first falling one the server got, while attacks go through at once. {@code loss} is the chance per tick that
     * the uplink stalls for 40-150 ms, in the air and on the ground, {@code splitLoss} the chance per attack that only
     * what follows it does, for 40-250 ms.
     */
    private static CriticalsChecks lagFight(long holdMs, boolean holdAll, double loss, double splitLoss, long seed,
                                            double share) {
        Random random = new Random(seed);
        List<long[]> events = new ArrayList<>(); // {arrival, kind, a, b}: 0 tx sent, 1 answer, 2 tick, 3 attack
        long ms = 1_000_000L;
        long end = 60_000L;
        List<long[]> downlink = new ArrayList<>();
        short id = -1;
        for (long t = 5; t < end; t += 50) {
            events.add(new long[]{t * ms, 0, id, 0});
            downlink.add(new long[]{(t + 10) * ms, id});
            id = (short) (id == Short.MIN_VALUE + 1 ? -1 : id - 1);
        }
        List<long[]> held = new ArrayList<>();
        long holdUntil = -1;
        long stallUntil = -1;
        int next = 0;
        long nextTick = 0;
        double y = 64;
        double motion = 0;
        boolean onGround = true;
        int groundTicks = 0;
        boolean heldThisJump = false;
        boolean fallSent = false;
        for (long t = 0; t < end - 1000; t += 10) {
            long uplink = Math.max(t, stallUntil) + 10;
            if (holdUntil >= 0 && t >= holdUntil) {
                for (long[] e : held) {
                    e[0] = uplink * ms + e[0];
                    events.add(e);
                }
                held.clear();
                holdUntil = -1;
            }
            boolean holding = holdUntil >= 0;
            while (next < downlink.size() && downlink.get(next)[0] <= t * ms) {
                long[] answer = {0, 1, downlink.get(next)[1], 0};
                next++;
                if (holding && holdAll) {
                    held.add(answer);
                } else {
                    answer[0] = uplink * ms;
                    events.add(answer);
                }
            }
            while (nextTick <= t) {
                nextTick += 50;
                if (random.nextDouble() < loss) {
                    stallUntil = t + 40 + random.nextInt(110);
                    uplink = stallUntil + 10;
                }
                if (onGround) {
                    groundTicks++;
                    if (groundTicks >= 4 + random.nextInt(4)) {
                        motion = 0.42D;
                        groundTicks = 0;
                        heldThisJump = false;
                    }
                }
                if (motion != 0 || !onGround) {
                    y += motion;
                    motion = (motion - 0.08D) * 0.98D;
                    onGround = y <= 64;
                    if (onGround) {
                        y = 64;
                        motion = 0;
                    }
                }
                boolean sentFall = fallSent;
                fallSent = !onGround && motion < -0.08D && !holding;
                if (holdMs > 0 && !onGround && sentFall && !heldThisJump) {
                    heldThisJump = true;
                    if (random.nextDouble() < share) {
                        holdUntil = t + holdMs;
                        holding = true;
                    }
                }
                if (random.nextInt(3) == 0) {
                    events.add(new long[]{uplink * ms, 3, 0, 0});
                    if (random.nextDouble() < splitLoss) {
                        // The segment with the flying packet is lost: it and what follows wait for the resend.
                        stallUntil = t + 40 + random.nextInt(210);
                        uplink = stallUntil + 10;
                    }
                }
                long[] flying = {100_000L, 2, Double.doubleToLongBits(y), onGround ? 1 : 0};
                if (holding) {
                    held.add(flying);
                } else {
                    flying[0] += uplink * ms;
                    events.add(flying);
                }
            }
        }
        // Stable sort: packets of one arrival time keep the order they were sent in.
        events.sort((a, b) -> Long.compare(a[0], b[0]));
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "lag");
        CriticalsChecks checks = new CriticalsChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(checks);
        double px = 0;
        for (long[] e : events) {
            if (e[1] == 0) {
                ctx.serverTransaction(e[0], 0, (short) e[2], false);
            } else if (e[1] == 1) {
                ctx.clientTransaction(e[0], 0, (short) e[2], false);
            } else if (e[1] == 3) {
                ctx.clientSwing(e[0]);
                ctx.clientAttack(e[0], TARGET);
            } else {
                px += 0.25D;
                ctx.clientFlying(e[0], true, px, Double.longBitsToDouble(e[2]), 0, false, 0, 0, e[3] != 0);
            }
        }
        return checks;
    }

    private static final class Result {
        final CriticalsChecks checks;

        Result(CriticalsChecks checks) {
            this.checks = checks;
        }

        @Override
        public String toString() {
            return String.format("jumps %d, air %.3f, ground %.3f, C failed %d", checks.airPhases(),
                    checks.airMedian(), checks.groundMedian(), checks.failures(CheckType.CRITICALS_C));
        }
    }

    /**
     * A fight of jump-and-hit cycles over a jittery 40 ms connection. The server writes a transaction every 50 ms;
     * the client answers them every 10 ms frame, whatever its timer, and runs its ticks at {@code airSpeed} on the
     * way down, then at double speed on the ground until it caught up, for at most {@code boostMs}.
     */
    private static Result simulate(double airSpeed, long boostMs, long seed) {
        return simulate(airSpeed, boostMs, seed, 100, 15, false);
    }

    /**
     * {@code fps}: frames a second, each 5 % shorter or longer (none at 100); {@code hops}: holds the jump key.
     */
    private static Result simulate(double airSpeed, long boostMs, long seed, double fps, int jitterMs, boolean hops) {
        return simulate(airSpeed, boostMs, seed, fps, jitterMs, hops, 1.0D);
    }

    /** {@code share}: the share of the falls that are slowed. */
    private static Result simulate(double airSpeed, long boostMs, long seed, double fps, int jitterMs, boolean hops,
                                   double share) {
        return simulate(airSpeed, boostMs, seed, fps, jitterMs, hops, share, 1.0D);
    }

    /** {@code fast}: the timer in the other falls. */
    private static Result simulate(double airSpeed, long boostMs, long seed, double fps, int jitterMs, boolean hops,
                                   double share, double fast) {
        return simulate(airSpeed, boostMs, seed, fps, jitterMs, hops, share, fast, 0);
    }

    /** {@code freezeMs}: how long the client freezes about every 17 s, from the seventh on (0: never). */
    private static Result simulate(double airSpeed, long boostMs, long seed, double fps, int jitterMs, boolean hops,
                                   double share, double fast, long freezeMs) {
        VanillaTimer clock = new VanillaTimer();
        long nextFreeze = freezeMs == 0 ? Long.MAX_VALUE : 6_000_000_000L + new Random(seed).nextInt(1000) * 1_000_000L;
        Random random = new Random(seed);
        Random picks = new Random(seed);
        boolean slowed = true;
        List<long[]> events = new ArrayList<>(); // {arrival, kind, a, b}: kind 0 tx sent, 1 tx answer, 2 tick
        long oneWay = 20_000_000L;
        long frame = (long) (1e9D / fps);
        long end = 60_000_000_000L;
        long lastUp = 0;
        long lastDown = 0;
        // Server transactions.
        List<long[]> downlink = new ArrayList<>();
        short id = -1;
        for (long t = 0; t < end; t += TICK) {
            events.add(new long[]{t, 0, id, 0});
            long arrive = Math.max(lastDown, t + oneWay + (long) (random.nextDouble() * 15_000_000L));
            lastDown = arrive;
            downlink.add(new long[]{arrive, id});
            id = (short) (id == Short.MIN_VALUE + 1 ? -1 : id - 1);
        }
        int next = 0;
        double timer = 0;
        double debtMs = 0;
        long boostLeft = 0;
        int tickNo = 0;
        double y = 64;
        double motion = 0;
        boolean onGround = true;
        int groundTicks = 0;
        for (long t = 0; t < end - 2_000_000_000L; t += frame) {
            if (fps != 100) {
                frame = (long) (1e9D / fps * (0.95D + 0.1D * random.nextDouble()));
            }
            double elapsed = frame / 1e6;
            if (t >= nextFreeze) {
                nextFreeze += (17_000L + freezeMs) * 1_000_000L;
                elapsed += freezeMs;
                t += freezeMs * 1_000_000L;
            }
            while (next < downlink.size() && downlink.get(next)[0] <= t) {
                long arrive = Math.max(lastUp, t + oneWay + (long) (random.nextDouble() * jitterMs * 1_000_000L));
                lastUp = arrive;
                events.add(new long[]{arrive, 1, downlink.get(next)[1], 0});
                next++;
            }
            double speed = 1.0D;
            if (!onGround && motion < 0 && (slowed || fast != 1.0D)) {
                // The Timer mode slows the timer only on the way down.
                speed = slowed ? airSpeed : fast;
                debtMs += frame / 1e6 * (1.0D - speed);
            } else if (debtMs > 0 && boostLeft > 0) {
                speed = 2.0D;
                debtMs -= frame / 1e6;
                boostLeft -= frame;
            }
            timer += clock.frame(elapsed) * speed / 50.0D;
            while (timer >= 1.0D) {
                timer -= 1.0D;
                tickNo++;
                boolean attack = false;
                if (onGround) {
                    groundTicks++;
                    if (hops || groundTicks >= 4 + random.nextInt(4)) {
                        motion = 0.42D;
                        groundTicks = 0;
                    }
                }
                if (motion != 0 || !onGround) {
                    y += motion;
                    motion = (motion - 0.08D) * 0.98D;
                    onGround = y <= 64;
                    if (onGround) {
                        y = 64;
                        motion = 0;
                        boostLeft = boostMs * 1_000_000L;
                        slowed = picks.nextDouble() < share;
                    } else {
                        attack = motion < 0 && random.nextInt(3) == 0;
                    }
                }
                long arrive = Math.max(lastUp, t + oneWay + (long) (random.nextDouble() * jitterMs * 1_000_000L));
                lastUp = arrive;
                events.add(new long[]{arrive, 2, Double.doubleToLongBits(y), (onGround ? 1 : 0) | (attack ? 2 : 0)});
            }
        }
        events.sort((a, b) -> Long.compare(a[0], b[0]));
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        CriticalsChecks checks = new CriticalsChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        double px = 0;
        for (long[] e : events) {
            if (e[1] == 0) {
                ctx.serverTransaction(e[0], 0, (short) e[2], false);
            } else if (e[1] == 1) {
                ctx.clientTransaction(e[0], 0, (short) e[2], false);
            } else {
                if ((e[3] & 2) != 0) {
                    ctx.clientSwing(e[0]);
                    ctx.clientAttack(e[0], TARGET);
                }
                px += 0.25D;
                ctx.clientFlying(e[0], true, px, Double.longBitsToDouble(e[2]), 0, false, 0, 0, (e[3] & 1) != 0);
            }
        }
        return new Result(checks);
    }
}
