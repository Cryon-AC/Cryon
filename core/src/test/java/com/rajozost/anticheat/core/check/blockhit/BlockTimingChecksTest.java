package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.ModernClient;
import com.rajozost.anticheat.core.sim.HurtBlockSimulation;
import com.rajozost.anticheat.core.sim.HurtBlockSimulation.Blocker;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlockHitB: blocks that count the ticks since the last hit taken, against hands that aim at the next one. */
class BlockTimingChecksTest {

    private static final class Fight {
        final int[] confirmed = new int[1];
        final BlockTimingChecks checks = new BlockTimingChecks(CheckConfig::defaults,
                v -> confirmed[0] += v.confirmed ? 1 : 0);
        final HurtBlockSimulation.Config config = new HurtBlockSimulation.Config();

        /** Five minutes. */
        Fight(long seed, Consumer<HurtBlockSimulation.Config> tweak) {
            config.seed = seed;
            tweak.accept(config);
            PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
            player.addListeners(checks);
            new HurtBlockSimulation(config, player).run();
        }
    }

    private static void line(HurtBlockSimulation.Config c, double latencyMs, double jitterMs, double fps) {
        c.latencyMs = latencyMs;
        c.jitterMs = jitterMs;
        c.fps = fps;
    }

    private static final double[][] LINES = {{5, 1, 200}, {25, 3, 60}, {50, 15, 200}, {100, 10, 30}};

    @Test
    void modulesThatCountTheirHurtTimeAreConfirmed() {
        for (double[] line : LINES) {
            for (int hurtTime : new int[]{1, 4, 6}) {
                for (double range : new double[]{3.0D, 3.5D}) {
                    Fight f = new Fight(hurtTime, c -> {
                        line(c, line[0], line[1], line[2]);
                        c.blocker = Blocker.MODULE;
                        c.hurtTime = hurtTime;
                        c.range = range;
                    });
                    assertTrue(f.confirmed[0] > 0, line[0] + " ms, hurt time " + hurtTime + ", range " + range
                            + ": " + f.checks.mostEvidence());
                }
            }
        }
    }

    @Test
    void modulesThatMissSomeHitsOrComeLateForSomeAreConfirmed() {
        Fight skips = new Fight(3, c -> {
            c.blocker = Blocker.MODULE;
            c.durationMs = 600_000;
            c.skips = 0.5D;
        });
        Fight late = new Fight(4, c -> {
            c.blocker = Blocker.MODULE;
            c.durationMs = 600_000;
            c.late = 0.1D;
        });
        assertTrue(skips.confirmed[0] > 0, "" + skips.checks.mostEvidence());
        assertTrue(late.confirmed[0] > 0, "" + late.checks.mostEvidence());
    }

    /** Hands no player has: they know the opponent's rhythm and are 20-50 ms off for five minutes. */
    @Test
    void handsThatAimAtTheNextHitAreNot() {
        long seed = 1;
        for (double[] line : LINES) {
            for (double spread : new double[]{20, 30, 50}) {
                for (double aim : new double[]{190, 320, 345}) {
                    Fight f = new Fight(seed++, c -> {
                        line(c, line[0], line[1], line[2]);
                        c.aimMs = aim;
                        c.spreadMs = spread;
                        c.slack = 1;
                    });
                    assertEquals(0, f.checks.failures(), line[0] + " ms, " + aim + " +- " + spread);
                    assertTrue(f.checks.mostEvidence() < Evidence.FIRST * 0.75D, "" + f.checks.mostEvidence());
                    assertTrue(f.checks.judged() > 100, "" + f.checks.judged());
                }
            }
        }
    }

    /** Both hit whenever they can, so for a while every own hit comes as long after the opponent's as the one before. */
    @Test
    void blocksAfterOwnHitsAndButtonsPressedAllTheTimeAreNot() {
        for (double cps : new double[]{3, 8, 14, 25, 40}) {
            for (Blocker blocker : new Blocker[]{Blocker.OWN_HITS, Blocker.SPAMS}) {
                Fight f = new Fight((long) cps, c -> {
                    c.blocker = blocker;
                    c.cps = cps;
                    c.cpsSpread = 0.05D;
                    c.aimMs = 70;
                    c.spreadMs = 25;
                    c.slack = 0;
                });
                assertEquals(0, f.checks.failures(), blocker + " " + cps);
                assertTrue(f.checks.mostEvidence() < Evidence.FIRST / 2.0D, "" + f.checks.mostEvidence());
            }
        }
    }

    /** {@code after}: the ticks from the hit to the block. */
    private static BlockTimingChecks modern(int protocol, boolean tickEnd, int pingMs, IntSupplier after) {
        BlockTimingChecks checks = new BlockTimingChecks(CheckConfig::defaults, v -> { });
        ModernClient c = new ModernClient(protocol, tickEnd, pingMs, 5, 1, checks);
        for (int hit = 0; hit < 150; hit++) {
            int ticks = after.getAsInt();
            c.hitPlayer();
            boolean blocks = false;
            int length = 14 + c.r.nextInt(3);
            for (int i = 0; i < length; i++) {
                c.begin();
                if (blocks) {
                    c.release();
                    blocks = false;
                } else if (c.sinceKnockback == ticks) {
                    c.block();
                    blocks = true;
                }
                c.end(0.1D, c.r.nextInt(3) != 0);
            }
        }
        return checks;
    }

    @Test
    void everyReleaseIsJudged() {
        Random hand = new Random(5);
        for (int protocol : ModernClient.RELEASES) {
            for (boolean tickEnd : new boolean[]{false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                String where = Protocols.name(protocol) + (tickEnd ? " tick end" : "");
                BlockTimingChecks module = modern(protocol, tickEnd, 60, () -> 6);
                BlockTimingChecks player = modern(protocol, tickEnd, 60,
                        () -> (int) Math.round(6.2D + 0.6D * hand.nextGaussian()));
                assertTrue(module.failures() > 0, where + " " + module.judged() + " " + module.mostEvidence());
                assertEquals(0, player.failures(), where);
                assertTrue(player.judged() > 50, where + " " + player.judged());
            }
        }
    }
}
