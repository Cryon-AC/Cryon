package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * FakeLagD over five minutes with seven fights: lossy lines, Wi-Fi, freezes, low frame rates and steady clickers never
 * fail; a FakeLag that flushes on attack does, at any ping.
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

    @Test
    void poissonTail() {
        assertEquals(1.0, FlushChecks.poissonTail(0, 3.0), 1e-12);
        assertEquals(1 - Math.exp(-2.0), FlushChecks.poissonTail(1, 2.0), 1e-12);
        assertTrue(FlushChecks.poissonTail(9, 1.0) < 1e-5);
        assertTrue(FlushChecks.poissonTail(4, 1.0) > 1e-2);
    }
}
