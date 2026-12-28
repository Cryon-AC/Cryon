package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.Chance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityG: the opponent stands 2 blocks east and hits the player every 10-14 ticks (knockback processed in one tick);
 * the player clicks like a model hand or clicker, with or without an attack-reduce module.
 */
class VelocityHitChecksTest {

    private static final int TARGET = 7;

    /** One fight. {@code module} is the chance the module adds a hit in the knockback tick. */
    private static final class Fight {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final VelocityHitChecks checks = new VelocityHitChecks(CheckConfig::defaults, raised::add);
        long ticks;
        long t = 10;
        short tx = -10;

        Fight() {
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            tick(false, false);
            tick(false, false);
        }

        void tick(boolean knockback, boolean click) {
            t = ++ticks * 50_000_000L;
            if (knockback) {
                ctx.serverTransaction(t++, 0, tx, false);
                ctx.serverEntityVelocity(t++, 1, 3000, 3600, 1000);
                ctx.serverTransaction(t++, 0, (short) (tx - 1), false);
                ctx.clientTransaction(t++, 0, tx, true);
                ctx.clientTransaction(t++, 0, (short) (tx - 1), true);
                tx -= 2;
            }
            if (click) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90.0F, 0F, true);
        }

        /**
         * {@code ticks} of fighting: a hand or clicker at {@code cps} (1-tick jitter {@code sd}), knockbacks every 10-14
         * ticks; after each the hand clicks faster for a few ticks from {@code react} on ({@code burst}), or stops.
         */
        void run(Random r, double cps, double sd, double module, int react, boolean burst, int ticks) {
            int nextClick = 1;
            int nextKb = 12;
            int sinceKb = 100;
            for (int i = 0; i < ticks; i++) {
                boolean kb = --nextKb <= 0;
                if (kb) {
                    nextKb = 10 + r.nextInt(5);
                    sinceKb = 0;
                } else {
                    sinceKb++;
                }
                boolean click = false;
                if (--nextClick <= 0) {
                    double mean = 20.0D / cps;
                    if (sinceKb >= react && sinceKb < react + 4) {
                        mean = burst ? mean * 0.6D : mean * 3.0D;
                    }
                    nextClick = Math.max(1, (int) Math.round(mean + r.nextGaussian() * sd));
                    click = true;
                }
                if (kb && !click && r.nextDouble() < module) {
                    click = true;
                }
                tick(kb, click);
            }
        }
    }

    @Test
    void reduceModuleOverClickerFails() {
        for (double cps : new double[] {7.0D, 10.0D, 12.0D}) {
            Fight f = new Fight();
            f.run(new Random((long) cps), cps, 0.8D, 1.0D, 3, true, 2400);
            assertTrue(f.checks.violations() > 0, cps + " cps: " + f.checks.samples() + " " + f.raised);
        }
    }

    @Test
    void reduceModuleSometimesFails() {
        // The module adds its hit in 80 % of the knockback ticks the hand would have missed, over a 9 cps hand.
        Fight f = new Fight();
        f.run(new Random(5), 9.0D, 1.0D, 0.8D, 3, true, 4800);
        assertTrue(f.checks.violations() > 0, f.raised.toString());
    }

    @Test
    void handsPass() {
        int sessions = 0;
        for (int seed = 0; seed < 200; seed++) {
            Random r = new Random(1000 + seed);
            double cps = 5.0D + r.nextDouble() * 12.0D;
            Fight f = new Fight();
            f.run(r, cps, 0.5D + r.nextDouble(), 0.0D, 3 + r.nextInt(4), r.nextBoolean(), 3000);
            assertEquals(0, f.checks.failures(), "seed " + seed + " cps " + cps + ": " + f.raised);
            assertTrue(f.checks.samples() > 100);
            sessions++;
        }
        assertEquals(200, sessions);
    }

    /**
     * #248: a module that adds its hit to only part of the knockback ticks the hand would miss, over a fast hand,
     * passed the 40-knockback window every time (12 cps, 60 %: 0 of 10 fights in 5 min; 15 cps, 80 %: 0 of 10). The
     * windows of 120 and 300 knockbacks catch it in a longer fight: 12 cps with 50 % and 15 cps with 60 % within
     * 6000 ticks (5 min) on every seed here.
     */
    @Test
    void partialModuleOverFastHandIsCaughtInALongFight() {
        double[][] cases = {{12.0D, 0.5D}, {15.0D, 0.6D}, {9.0D, 0.4D}};
        for (double[] c : cases) {
            for (int seed = 0; seed < 3; seed++) {
                Fight f = new Fight();
                f.run(new Random(77 + seed * 31 + (long) (c[0] * 7)), c[0], 0.8D, c[1], 3, true, 6000);
                assertTrue(f.checks.violations() > 0, c[0] + " cps, module " + c[1] + ", seed " + seed + ": lowest "
                        + f.checks.lowestLog());
            }
        }
    }

    /** #248: hands over long fights (10 min, about 1000 knockbacks), where every window is full: no failure. */
    @Test
    void handsPassLongFights() {
        for (int seed = 0; seed < 100; seed++) {
            Random r = new Random(5000 + seed);
            double cps = 5.0D + r.nextDouble() * 12.0D;
            Fight f = new Fight();
            f.run(r, cps, 0.5D + r.nextDouble(), 0.0D, 3 + r.nextInt(4), r.nextBoolean(), 12000);
            assertEquals(0, f.checks.failures(), "seed " + seed + " cps " + cps + ": " + f.raised);
            assertTrue(f.checks.samples() > 300, "seed " + seed + ": " + f.checks.samples());
        }
    }

    @Test
    void butterflyAtEveryTickPasses() {
        // 20 cps: a hit in nearly every tick, before the knockback as in it.
        Fight f = new Fight();
        f.run(new Random(9), 20.0D, 0.3D, 0.0D, 3, true, 3000);
        assertEquals(0, f.checks.failures(), f.raised.toString());
    }

    /**
     * Review 2026-12-21: with no hit next to any knockback the baseline was 0, so a single hit in a knockback tick had
     * a tail of 10^-infinity (an infinite magnitude) and failed at once. A slow, timed hitter: one hit 5 ticks before
     * each knockback, and once in its tick.
     */
    @Test
    void aSingleHitInTheTickAfterNoneNextToItPasses() {
        Fight f = new Fight();
        for (int k = 0; k < 40; k++) {
            for (int i = 0; i < 12; i++) {
                boolean kb = i == 11;
                f.tick(kb, i == 6 || kb && k == 30);
            }
        }
        assertTrue(f.checks.samples() >= 30, "samples " + f.checks.samples());
        assertEquals(0, f.checks.failures(), f.raised.toString());
        for (Violation v : f.raised) {
            assertTrue(Double.isFinite(v.magnitude), v.toString());
        }
    }

    @Test
    void baselineIsNeverZero() {
        for (int knockbacks = 1; knockbacks <= VelocityHitChecks.WINDOW; knockbacks++) {
            double p = VelocityHitChecks.baseline(0, knockbacks * VelocityHitChecks.BASE_TICKS);
            assertTrue(p > 0.0D && p < 1.0D, knockbacks + ": " + p);
            assertTrue(Double.isFinite(Chance.log10Binomial(knockbacks, knockbacks, p)), knockbacks + ": " + p);
        }
        // Hits next to the knockbacks: the prior raises the allowance (rate plus two standard errors) by under one
        // percentage point over a full window (0.6 at 10 % hits, 0.06 at 40 %).
        int ticks = VelocityHitChecks.WINDOW * VelocityHitChecks.BASE_TICKS;
        for (int hits = 16; hits <= ticks / 2; hits += 16) {
            double raw = (double) hits / ticks;
            double before = raw + 2.0D * Math.sqrt(raw * (1.0D - raw) / (ticks * 0.5D));
            double p = VelocityHitChecks.baseline(hits, ticks);
            assertEquals(before, p, 0.01D, hits + " hits");
        }
    }

    @Test
    void tailIsBinomial() {
        assertEquals(Math.log10(Math.pow(0.5D, 20)), Chance.log10Binomial(20, 20, 0.5D), 1e-9);
        assertEquals(0.0D, Chance.log10Binomial(20, 0, 0.5D), 1e-12);
        // P(X >= 1) for n = 2, p = 0.5: 0.75.
        assertEquals(Math.log10(0.75D), Chance.log10Binomial(2, 1, 0.5D), 1e-9);
    }
}
