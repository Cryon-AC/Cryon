package com.rajozost.anticheat.core.check.pingspoof;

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
 * PingSpoofH over the network simulation with knockback that moves the client: every connection, frame rate and lag
 * cheat that keeps the order passes; answers held while the ticks go out fail, down to a few milliseconds.
 */
class KnockbackOrderChecksTest {

    private static final long[] SEEDS = {1, 2, 3, 4};

    private static KnockbackOrderChecks run(long seed, double lineMs, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.knockbackMoves = true;
        c.down.baseMs = c.up.baseMs = lineMs / 2;
        c.down.jitterMs = c.up.jitterMs = Math.max(3, lineMs / 8);
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        KnockbackOrderChecks checks = new KnockbackOrderChecks(CheckConfig::defaults,
                v -> assertEquals(CheckType.PINGSPOOF_H, v.check));
        ctx.addListeners(checks);
        new NetworkSimulation(c, ctx).run();
        return checks;
    }

    private static void legit(String name, Consumer<NetworkSimulation.Config> tweak) {
        for (double line : new double[]{10, 80, 300}) {
            for (long seed : SEEDS) {
                KnockbackOrderChecks k = run(seed, line, tweak);
                String where = name + " at " + line + " ms, seed " + seed;
                assertEquals(0, k.ahead(), where + ": knockbacks ahead of their answer");
                assertEquals(0, k.failures(), where);
                assertTrue(k.inOrder() > 0, where + ": no knockback read");
            }
        }
    }

    @Test
    void everyConnectionKeepsTheOrder() {
        legit("clean", c -> { });
        legit("5 % loss", c -> c.down.loss = c.up.loss = 0.05);
        legit("Wi-Fi bursts both ways", c -> {
            c.down.burstsPerSecond = c.up.burstsPerSecond = 1;
            c.down.burstMaxMs = c.up.burstMaxMs = 500;
        });
        legit("downlink holds", c -> {
            c.down.burstsPerSecond = 2;
            c.down.burstMinMs = 100;
            c.down.burstMaxMs = 800;
        });
        legit("freezes", c -> c.freezes = new long[][]{{30_000, 30_300}, {70_000, 70_450}, {88_000, 89_500}});
        legit("4 fps, steady (tabbed out)", c -> {
            c.fps = 4;
            c.steadyFrames = true;
        });
        legit("15 fps", c -> c.fps = 15);
        legit("300 fps", c -> c.fps = 300);
    }

    @Test
    void lagCheatsThatKeepTheOrderPass() {
        for (NetworkSimulation.Cheat cheat : new NetworkSimulation.Cheat[]{NetworkSimulation.Cheat.BACKTRACK,
                NetworkSimulation.Cheat.FAKELAG, NetworkSimulation.Cheat.CONSTANT_DELAY,
                NetworkSimulation.Cheat.PINGSPOOF_KEEPALIVE}) {
            for (long seed : SEEDS) {
                KnockbackOrderChecks k = run(seed, 20, c -> {
                    c.cheat = cheat;
                    c.cheatMs = 200;
                });
                assertEquals(0, k.failures(), cheat + ", seed " + seed);
            }
        }
    }

    @Test
    void answersHeldWhileTheTicksGoOutFail() {
        for (long hold : new long[]{10, 20, 30, 60, 94, 200, 500}) {
            // 10 ms is caught where a tick falls inside the hold: often on a 20 ms line, rarely on a 150 ms one.
            for (double line : new double[]{20, 150}) {
                long ahead = 0;
                long judged = 0;
                int confirmed = 0;
                for (long seed : SEEDS) {
                    KnockbackOrderChecks k = run(seed, line, c -> {
                        c.cheat = NetworkSimulation.Cheat.PINGSPOOF;
                        c.cheatMs = hold;
                    });
                    ahead += k.ahead();
                    judged += k.judged();
                    confirmed += k.violations() > 0 ? 1 : 0;
                    if (hold >= 20) {
                        assertTrue(k.violations() > 0, "PingSpoof " + hold + " ms at " + line + " ms, seed " + seed
                                + ": " + k.ahead() + " of " + k.judged() + " knockbacks ahead");
                    }
                }
                System.out.printf("PingSpoof %d ms, %.0f ms line: %d of %d knockbacks ahead, confirmed in %d/%d%n",
                        hold, line, ahead, judged, confirmed, SEEDS.length);
            }
        }
        for (long seed : SEEDS) {
            KnockbackOrderChecks k = run(seed, 20, c -> {
                c.cheat = NetworkSimulation.Cheat.TRANSACTION_DELAY;
                c.cheatMs = 60;
            });
            assertTrue(k.violations() > 0, "only C0F held 60 ms, seed " + seed);
        }
    }
}
