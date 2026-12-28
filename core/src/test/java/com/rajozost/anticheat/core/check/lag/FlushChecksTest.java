package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * FakeLagD over five minutes with seven fights: lossy lines, Wi-Fi, freezes, low frame rates and steady clickers never
 * fail; a FakeLag that flushes on attack, a LagRange and an aura in a client that sleeps do, at any ping.
 */
class FlushChecksTest {

    private static final long[] SEEDS = {1, 2, 3, 4};
    private static final long MS = 1_000_000L;

    private static FlushChecks run(long seed, double lineMs, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.durationMs = 300_000;
        c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}, {140_000, 170_000},
                {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
        c.down.baseMs = c.up.baseMs = lineMs / 2;
        c.down.jitterMs = c.up.jitterMs = Math.max(3, lineMs / 8);
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        FlushChecks checks = new FlushChecks(CheckConfig::defaults, v -> assertEquals(CheckType.FAKELAG_D, v.check));
        ctx.addListeners(checks);
        new NetworkSimulation(c, ctx).run();
        return checks;
    }

    private static void legit(String name, Consumer<NetworkSimulation.Config> tweak) {
        for (double line : new double[]{20, 80, 150}) {
            for (long seed : SEEDS) {
                FlushChecks d = run(seed, line, tweak);
                assertEquals(0, d.failures(), name + " at " + line + " ms, seed " + seed + ": " + d.hits() + " of "
                        + d.judged() + " stalls ended by an attack");
            }
        }
    }

    private static void fixedClicker(NetworkSimulation.Config c, double cps) {
        c.clicker = NetworkSimulation.Clicker.FIXED;
        c.cpsMin = cps;
        c.clickJitterMs = 15;
    }

    @Test
    void legitLinesNeverFail() {
        legit("clean", c -> { });
        legit("3 % loss", c -> c.down.loss = c.up.loss = 0.03);
        legit("8 % loss", c -> c.down.loss = c.up.loss = 0.08);
        legit("Wi-Fi bursts both ways", c -> {
            c.down.burstsPerSecond = c.up.burstsPerSecond = 1;
            c.down.burstMaxMs = c.up.burstMaxMs = 500;
        });
        legit("uplink holds 150-600 ms every second", c -> {
            c.up.burstsPerSecond = 1;
            c.up.burstMinMs = 150;
            c.up.burstMaxMs = 600;
        });
        legit("freezes", c -> c.freezes = new long[][]{{30_000, 30_300}, {70_000, 70_450}, {150_000, 150_900},
                {200_000, 200_250}, {240_000, 241_500}});
        legit("4 fps", c -> {
            c.fps = 4;
            c.steadyFrames = true;
        });
        legit("15 fps", c -> c.fps = 15);
        // A steady clicker's next click can coincide with a retransmission timeout; the null hypothesis is its own.
        for (double cps : new double[]{3, 5, 7, 10}) {
            legit("fixed " + cps + " CPS, 5 % loss", c -> {
                fixedClicker(c, cps);
                c.down.loss = c.up.loss = 0.05;
            });
        }
    }

    @Test
    void fakeLagThatFlushesOnAttackFails() {
        for (double line : new double[]{20, 80, 150}) {
            for (long seed : SEEDS) {
                FlushChecks d = run(seed, line, c -> {
                    c.cheat = NetworkSimulation.Cheat.RANDOM_FAKELAG;
                    c.cheatMs = 600;
                    c.cheatMinMs = 300;
                    c.recoilMs = 250;
                });
                assertTrue(d.failures() > 0, "FakeLag at " + line + " ms, seed " + seed + ": " + d.hits() + " of "
                        + d.judged() + " stalls ended by an attack");
            }
        }
    }

    /** Short holds that mostly end on their own timer: a third to a half of them wait for the hit. */
    @Test
    void fakeLagThatSometimesFlushesOnAttackFails() {
        for (double line : new double[]{20, 80, 150}) {
            for (long seed : SEEDS) {
                FlushChecks d = run(seed, line, c -> {
                    c.cheat = NetworkSimulation.Cheat.RANDOM_FAKELAG;
                    c.cheatMs = 200;
                    c.cheatMinMs = 60;
                    c.recoilMs = 150;
                });
                assertTrue(d.failures() > 0, "FakeLag at " + line + " ms, seed " + seed + ": " + d.hits() + " of "
                        + d.judged() + " stalls ended by an attack");
            }
        }
    }

    /** One tick: an optional attack (swing, use entity), then the flying packet. */
    private static void tick(PlayerContext ctx, long at, boolean attack) {
        if (attack) {
            ctx.clientSwing(at);
            ctx.clientAttack(at, 2);
        }
        ctx.clientFlying(at, true, 0, 64, 0, true, 0f, 0f, true);
    }

    /**
     * A stall released by the attack's own packets (three duplicate ACKs or a SACKed later segment): the burst brought
     * fewer than four packets before the attack's tick. Never judged, however often; the same stalls with the packets
     * of a normal tick (answers) before the attack are.
     */
    @Test
    void aStallTheAttackItselfReleasedIsNotJudged() {
        for (boolean answers : new boolean[]{false, true}) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "test");
            FlushChecks d = new FlushChecks(CheckConfig::defaults, v -> { });
            ctx.addListeners(d);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(0, 2, 0, 64 * 32, 83);
            long t = 0;
            short tx = -1;
            for (int round = 0; round < 40; round++) {
                // Normal ticks with an attack every other tick (a fight), then a quiet tick.
                for (int i = 0; i < 10; i++) {
                    t += 50 * MS;
                    tick(ctx, t, i % 2 == 0 && i < 8);
                }
                // 160 ms without packets, then three ticks at once: the attack in the last.
                t += 160 * MS;
                tick(ctx, t, false);
                if (answers) {
                    ctx.serverTransaction(t - 100 * MS, 0, tx, false);
                    ctx.clientTransaction(t + MS / 10, 0, tx, true);
                    tx--;
                    ctx.serverTransaction(t - 60 * MS, 0, tx, false);
                    ctx.clientTransaction(t + MS / 5, 0, tx, true);
                    tx--;
                }
                tick(ctx, t + MS / 2, false);
                tick(ctx, t + MS, true);
                t += 50 * MS;
                tick(ctx, t, false);
            }
            if (answers) {
                assertTrue(d.judged() >= 30 && d.failures() > 0, d.hits() + " of " + d.judged());
            } else {
                assertEquals(0, d.judged());
            }
        }
    }

    /** A target that strafes in and out of reach, and a hand's own clicks. */
    private static void strafing(NetworkSimulation.Config c) {
        c.strafeHalfWidth = 4;
        c.clicker = NetworkSimulation.Clicker.HUMAN;
    }

    /** Stalls of every kind at any moment of a fight in which the target keeps walking in and out of reach. */
    @Test
    void stallsWhileTheTargetStrafesNeverFail() {
        long[] judged = new long[1];
        Consumer<Consumer<NetworkSimulation.Config>> never = tweak -> {
            for (double line : new double[]{20, 80, 150}) {
                for (long seed : SEEDS) {
                    FlushChecks d = run(seed, line, c -> {
                        strafing(c);
                        tweak.accept(c);
                    });
                    assertEquals(0, d.failures(), "at " + line + " ms, seed " + seed);
                    judged[0] += d.reachStalls();
                }
            }
        };
        never.accept(c -> c.down.loss = c.up.loss = 0.05);
        never.accept(c -> {
            c.up.burstsPerSecond = 1;
            c.up.burstMinMs = 120;
            c.up.burstMaxMs = 400;
        });
        never.accept(c -> {
            // A frame of 110-300 ms every other second of a fight.
            c.longFramesPerSecond = 0.5;
            c.longFrameMinMs = 110;
            c.longFrameMaxMs = 300;
        });
        assertTrue(judged[0] > 3_000, judged[0] + " stalls");
    }

    /**
     * LagRange that holds its packets and one that puts the client to sleep, with a player's own clicks: confirmed, and
     * a sleeping one (no other sign sees it) fails again and again, each time on at least 5 new stalls.
     */
    @Test
    void aLagRangeFails() {
        for (boolean sleeps : new boolean[]{false, true}) {
            for (int pause : new int[]{0, 500}) {
                for (int ms : new int[]{200, 300}) {
                    for (double line : new double[]{20, 80, 150}) {
                        for (long seed : SEEDS) {
                            lagRangeFails(sleeps, pause, ms, line, seed);
                        }
                    }
                }
            }
        }
    }

    private static void lagRangeFails(boolean sleeps, int pause, int ms, double line, long seed) {
        FlushChecks d = run(seed, line, c -> {
            strafing(c);
            c.cheat = NetworkSimulation.Cheat.LAG_RANGE;
            c.cheatMs = ms;
            c.cheatMinMs = ms * 7 / 10;
            c.recoilMs = pause;
            c.lagRangeFreezes = sleeps;
        });
        String what = (sleeps ? "sleep " : "hold ") + ms + " ms, pause " + pause + ", at " + line + " ms, seed " + seed + ": "
                + d.failures() + " failures, " + d.reachStalls() + " stalls";
        assertTrue(d.violations() > 0, what);
        if (sleeps) {
            assertTrue(d.failures() > 3 && d.reachStalls() > 4 * d.failures(), what);
        }
    }

    /** A slow computer hitches over its own hits, at once or when the answer shows, and the first hits follow an approach. */
    @Test
    void hitchesOverOwnHitsNeverFail() {
        for (double hitch : new double[]{80, 160}) {
            for (boolean answer : new boolean[]{false, true}) {
                for (double fps : new double[]{30, 60}) {
                    for (int width : new int[]{6, 8}) {
                        for (long seed : SEEDS) {
                            FlushChecks d = run(seed, 40, c -> {
                                strafing(c);
                                c.strafeHalfWidth = width;
                                c.targetDistance = 2.6;
                                c.fps = fps;
                                c.hitFrameMs = answer ? 0 : hitch;
                                c.hitAnswerFrameMs = answer ? hitch : 0;
                                c.fights = new long[][]{{20_000, 80_000}, {100_000, 160_000}, {180_000, 290_000}};
                            });
                            assertEquals(0, d.failures(), hitch + " ms (answer " + answer + ") at " + fps + " fps, width "
                                    + width + ", seed " + seed);
                        }
                    }
                }
            }
        }
    }

    /** TickBase of a single tick and LagRange below 100 ms: too short for the other signs, but always at the approach. */
    @Test
    void shortStallsAtEveryApproachFail() {
        for (NetworkSimulation.Cheat cheat : new NetworkSimulation.Cheat[]{NetworkSimulation.Cheat.TICKBASE_PAST,
                NetworkSimulation.Cheat.TICKBASE_FUTURE, NetworkSimulation.Cheat.LAG_RANGE}) {
            for (long seed : SEEDS) {
                // Past pauses first, like a hitch: the answers from its pause prove that it is none.
                double line = cheat == NetworkSimulation.Cheat.TICKBASE_PAST ? 20 : 20 + 60 * (seed % 3);
                FlushChecks d = run(seed, line, c -> {
                    strafing(c);
                    c.cheat = cheat;
                    c.tickShift = 1;
                    c.tickShiftCooldownMs = 1_000;
                    c.cheatMs = c.cheatMinMs = 70;
                    c.recoilMs = 500;
                });
                assertTrue(d.violations() > 0, cheat + ", seed " + seed + ": " + d.failures() + " failures, "
                        + d.reachStalls() + " stalls");
            }
        }
    }

    /** A client on a steady line, every frame a tick; {@link #sleep} stops its game thread. */
    private static final class Line {
        final List<Violation> violations = new ArrayList<>();
        CheckConfig config = CheckConfig.defaults();
        final FlushChecks checks = new FlushChecks(() -> config, violations::add);
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "line");
        final long rtt;
        long now;
        private short id = -1;

        Line(long rttMs, int protocol, int ticks) {
            rtt = rttMs * MS;
            ctx.addListeners(checks);
            ctx.clientVersion(0, protocol);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(0, 2, 0, 64 * 32, 83);
            ticks(ticks);
        }

        void answer(long at, long roundTrip) {
            ctx.serverTransaction(at - roundTrip, 0, id, false);
            ctx.clientTransaction(at, 0, id--, true);
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) {
                now += 50 * MS;
                answer(now - MS / 10, rtt);
                tick(ctx, now, false);
            }
        }

        void attack(int id) {
            ctx.clientSwing(now);
            ctx.clientAttack(now, id);
        }

        /** The server moves player {@code id} to {@code z} blocks in front, and the client shows it (3 steps). */
        void place(int id, double z) {
            ctx.serverEntityTeleport(now, id, 0, 64 * 32, (int) (z * 32), true);
            ticks(4);
        }

        /**
         * No frames for {@code ms}; the next one answers what the server wrote every 50 ms (first 30 ms after the last
         * tick, as far as it arrived) and runs {@code due} ticks, 0.1 ms apart, with an attack in those named (from 1).
         */
        void sleep(long ms, int due, int... attacks) {
            long frame = now + ms * MS;
            for (long sent = now + 30 * MS; sent + rtt <= frame; sent += 50 * MS) {
                answer(frame, frame - sent);
            }
            now = frame;
            catchUp(due, attacks);
        }

        void catchUp(int due, int... attacks) {
            for (int i = 1; i <= due; i++) {
                boolean attack = false;
                for (int a : attacks) {
                    attack |= a == i;
                }
                now += MS / 10;
                tick(ctx, now, attack);
            }
        }
    }

    /** Clicks of a frame are in its first tick: an attack behind it fails, once per stall, at any ping. */
    @Test
    void anAttackBehindTheFirstTickOfAFrameFails() {
        for (long ping : new long[]{0, 20, 150}) {
            Line line = new Line(ping, 47, 300);
            // The frame answered what was written 180 ms after the last tick: ticks 2 and 3 are proven to be its.
            line.sleep(180 + ping, 4, 2);
            assertEquals(1, line.violations.size(), ping + " ms");
            assertEquals(CheckType.FAKELAG_D, line.violations.get(0).check);
            line.ticks(20);
            line.sleep(180 + ping, 4, 3);
            assertEquals(2, line.violations.size(), ping + " ms");
            assertTrue(line.violations.get(1).confirmed);
            line.ticks(20);
            line.sleep(180 + ping, 4, 2, 3);
            assertEquals(3, line.violations.size(), "one failure per stall");
            assertEquals(3, line.checks.lateAttacks());
        }
    }

    @Test
    void anAttackThatMayBeAFramesFirstPasses() {
        Line line = new Line(20, 47, 300);
        // In the first tick; in the fourth, which 180 ms do not prove; in a frame of a single tick.
        line.sleep(200, 4, 1);
        line.ticks(20);
        line.sleep(200, 4, 4);
        line.ticks(20);
        line.sleep(110, 1, 1);
        line.ticks(20);
        // Behind an answer of its own frame: ticks held on the way and released with the answers between them.
        long last = line.now;
        line.now += 200 * MS;
        for (int i = 1; i <= 4; i++) {
            line.answer(line.now, line.now - last - i * 50 * MS + 25 * MS);
            line.catchUp(1, i > 1 ? 1 : 0);
        }
        line.ticks(20);
        assertEquals(0, line.checks.failures());
        assertEquals(0, line.checks.lateAttacks());
    }

    /** A frame runs ten ticks at most, so after a freeze of 560 ms the eleventh is the next frame's first. */
    @Test
    void theEleventhTickIsAnotherFrames() {
        for (int attacked : new int[]{10, 11}) {
            Line line = new Line(20, 47, 300);
            long last = line.now;
            // An answer 60 ms after the last tick (10 ms late on the way): the silence is under 500 ms.
            line.answer(last + 60 * MS, 30 * MS);
            line.now = last + 560 * MS;
            line.answer(line.now, 20 * MS);
            line.catchUp(11, attacked);
            assertEquals(attacked == 10 ? 1 : 0, line.checks.failures(), "attack in tick " + attacked);
        }
    }

    /** Ticks skipped while the frames went on answering are no freeze: the timer is not slow, the attack is judged. */
    @Test
    void framesWithoutTicksAreNoFreeze() {
        Line line = new Line(20, 47, 300);
        long last = line.now;
        for (int i = 1; i <= 12; i++) {
            line.answer(last + i * 50 * MS, 20 * MS);
        }
        line.now = last + 600 * MS;
        line.catchUp(4, 3);
        assertEquals(1, line.checks.failures());
    }

    /** Only ticks that arrive together are taken for one frame's: a click 25 or 120 ms behind the frame's first is not. */
    @Test
    void aTickOnItsOwnIsNotJudged() {
        for (long later : new long[]{25, 120}) {
            Line line = new Line(20, 47, 300);
            line.sleep(400, 1);
            line.now += later * MS;
            tick(line.ctx, line.now, true);
            line.ticks(5);
            assertEquals(0, line.checks.failures(), later + " ms later");
        }
    }

    /** A session's first seconds, other versions' frames and the slow timer after a long freeze. */
    @Test
    void lateAttacksNeedAKnownLineAndVanillaFrames() {
        Line fresh = new Line(20, 47, 190);
        fresh.sleep(200, 4, 2);
        assertEquals(0, fresh.checks.failures());
        fresh.ticks(20);
        fresh.sleep(200, 4, 2);
        assertEquals(1, fresh.checks.failures());

        // Transactions that began late: their floor and its spread are not known after a few seconds either.
        Line late = new Line(20, 47, 0);
        for (int i = 0; i < 300; i++) {
            late.now += 50 * MS;
            tick(late.ctx, late.now, false);
        }
        late.ticks(100);
        late.sleep(200, 4, 2);
        assertEquals(0, late.checks.failures());

        for (int protocol : new int[]{5, 340, 769}) {
            Line other = new Line(20, protocol, 300);
            other.sleep(200, 4, 2);
            assertEquals(0, other.checks.failures(), "protocol " + protocol);
        }

        Line slowed = new Line(20, 47, 300);
        slowed.sleep(1_500, 10, 2);
        slowed.ticks(150);
        slowed.sleep(200, 4, 2);
        assertEquals(0, slowed.checks.failures());
        slowed.ticks(60);
        slowed.sleep(200, 4, 2);
        assertEquals(1, slowed.checks.failures());
    }

    /** A LagRange by hand: player 2 walks from 5 blocks into reach while no packet comes, then is hit. */
    private static void approach(Line line) {
        line.ticks(20);
        line.place(2, 5.0D);
        line.ticks(20);
        long last = line.now;
        line.now += 150 * MS;
        for (int i = 1; i <= 3; i++) {
            line.answer(line.now, line.now - last - i * 50 * MS + 25 * MS);
            if (i == 1) {
                line.ctx.serverEntityTeleport(last, 2, 0, 64 * 32, 83, true);
                line.answer(line.now, line.now - last);
            }
            line.catchUp(1);
        }
        line.ticks(2);
        line.attack(2);
        line.ticks(1);
    }

    @Test
    void theTargetIsWhomThePlayerFights() {
        Line line = new Line(20, 47, 300);
        // Player 8 stands 5 blocks away and was hit first; the fight is with player 2.
        line.ctx.serverSpawnPlayer(line.now, 8, 0, 64 * 32, 160);
        line.ticks(5);
        line.attack(8);
        line.ticks(5);
        line.attack(2);
        for (int i = 0; i < 12; i++) {
            approach(line);
        }
        assertTrue(line.checks.failures() > 0, line.checks.reachStalls() + " stalls");
        assertEquals(12, line.checks.reachStalls());

        // The margin raises the limit; a target not hit for five seconds is no fight.
        Line lenient = new Line(20, 47, 300);
        lenient.config = lenient.config.with(CheckType.FAKELAG_D, new CheckSettings(true, true, 2.5D, 0.002D, 40.0D));
        lenient.attack(2);
        Line over = new Line(20, 47, 300);
        over.attack(2);
        for (int i = 0; i < 12; i++) {
            approach(lenient);
            over.ticks(100);
            approach(over);
        }
        assertEquals(12, lenient.checks.reachStalls());
        assertEquals(0, lenient.checks.failures());
        assertEquals(0, over.checks.reachStalls());
    }

    /** A gap of a client that skips idle ticks may be the player standing still until the target is in reach. */
    @Test
    void onlyClientsThatSendEveryTickAreJudgedByReach() {
        for (int protocol : new int[]{5, 47, 340, 769}) {
            for (boolean tickEnd : new boolean[]{false, true}) {
                Line line = new Line(20, protocol, 300);
                if (tickEnd) {
                    line.ctx.clientTickEnd(line.now);
                }
                line.attack(2);
                for (int i = 0; i < 12; i++) {
                    approach(line);
                }
                assertEquals(line.ctx.skipsTicks() ? 0 : 12, line.checks.reachStalls(), protocol + " " + tickEnd);
                assertEquals(!line.ctx.skipsTicks(), line.checks.failures() > 0, protocol + " " + tickEnd);
            }
        }
    }

    /** Hitting one player and then, after a stall, another who stood in reach all along is no approach. */
    @Test
    void switchingTargetsIsNoApproach() {
        Line line = new Line(20, 47, 300);
        line.ctx.serverSpawnPlayer(line.now, 8, 0, 64 * 32, 160);
        line.ticks(5);
        for (int i = 0; i < 30; i++) {
            line.attack(8);
            line.ticks(20);
            line.attack(8);
            line.ticks(20);
            line.now += 150 * MS;
            line.answer(line.now, 100 * MS);
            line.catchUp(3, 1);
            line.ticks(20);
        }
        assertEquals(0, line.checks.failures());
    }

    /** A line that reaches its floor once in 15 s and is 12 ms slower else proves less. */
    @Test
    void anUnsteadyLineProvesLess() {
        for (long slower : new long[]{0, 12}) {
            Line line = new Line(20, 47, 0);
            for (int i = 0; i < 300; i++) {
                line.now += 50 * MS;
                line.answer(line.now - MS / 10, line.rtt + (i % 290 == 0 ? 0 : slower * MS));
                tick(line.ctx, line.now, false);
            }
            // Written 90 ms after the last tick, so its frame began at least 110 ms after it: the second tick needs 105.
            long frame = line.now + 160 * MS;
            line.answer(frame, 70 * MS);
            line.now = frame;
            line.catchUp(3, 2);
            assertEquals(slower == 0 ? 1 : 0, line.checks.failures(), slower + " ms slower");
        }
    }
}
