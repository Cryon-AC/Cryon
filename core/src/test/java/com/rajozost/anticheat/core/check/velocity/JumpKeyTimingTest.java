package com.rajozost.anticheat.core.check.velocity;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityI and VelocityE for 1.21.2+ clients, whose jump key is seen ({@link JumpKeyDuel}). Players who time their jump
 * by hand are measured on their own: they aim at the hit and err by a spread and a habit (early or late), in
 * milliseconds. The best hand is assumed to err by 25 ms on a steady beat; hits that come a tick sooner or later than
 * the last one make that 35 ms. No trace has measured either yet.
 */
class JumpKeyTimingTest {

    private static final int KNOCKBACKS = 300;
    /** Ticks between hits: a combo as fast as the hurt time allows, and a loose fight. */
    private static final int[][] FIGHTS = {{10, 2}, {14, 11}};
    private static final double LIFT = 0.36D;
    /** The lowest chance (log10) a hand may reach: four decades short of the margin. */
    private static final double HAND_FLOOR = -2.0D;

    /** Aims every jump at the hit, {@code late} ms off its tick's middle on average, {@code spread} ms around that. */
    private static JumpKeyDuel.Hand aiming(double spread, double late, double tries) {
        return new JumpKeyDuel.Hand() {
            @Override
            public double aim(double hit, Random r) {
                return r.nextDouble() < tries ? hit - 0.5D + (late + spread * r.nextGaussian()) / 50.0D : Double.NaN;
            }
        };
    }

    private static JumpKeyDuel.Hand module(double share, double noise) {
        return new JumpKeyDuel.Hand() {
            @Override
            public double module() {
                return share;
            }

            @Override
            public double noise() {
                return noise;
            }
        };
    }

    private static void neverFails(String who, JumpKeyDuel.Hand hand, int seeds, double lift) {
        for (int[] f : FIGHTS) {
            for (int seed = 0; seed < seeds; seed++) {
                JumpKeyDuel.Result res = JumpKeyDuel.run(seed, hand, true, KNOCKBACKS, f[0], f[1], lift);
                String at = who + ", a hit every " + f[0] + "+ ticks, seed " + seed;
                assertEquals(0, res.failed, at);
                assertEquals(0, res.confirmedE, at + ": VelocityE");
                assertTrue(res.lowest > HAND_FLOOR, at + ": 10^" + res.lowest);
            }
        }
    }

    @Test
    void handsThatTimeTheirJumpNeverFail() {
        for (double spread : new double[]{35.0D, 50.0D, 80.0D}) {
            for (double late : new double[]{-40.0D, -25.0D, 0.0D, 25.0D, 40.0D}) {
                neverFails("spread " + spread + " ms, late " + late + " ms", aiming(spread, late, 1.0D), 20, LIFT);
            }
        }
        neverFails("every other hit", aiming(35.0D, 0.0D, 0.5D), 20, LIFT);
        neverFails("reacting after 200 ms", aiming(35.0D, 225.0D, 1.0D), 20, LIFT);
        neverFails("knockback higher than a jump", aiming(35.0D, 0.0D, 1.0D), 20, 0.435D);
    }

    /** The hurt time and the flight of a knockback last about as long, so landings and hits fall together. */
    @Test
    void handsThatJumpAtEveryLandingNeverFail() {
        for (double tries : new double[]{0.5D, 1.0D}) {
            neverFails("landing " + tries, new JumpKeyDuel.Hand() {
                @Override
                public double land(double landing, Random r) {
                    return r.nextDouble() < tries ? landing + 0.5D + 40.0D * r.nextGaussian() / 50.0D : Double.NaN;
                }
            }, 40, LIFT);
        }
        for (double noise : new double[]{0.02D, 0.05D, 0.2D}) {
            neverFails("random jumps " + noise, module(0.0D, noise), 20, LIFT);
        }
    }

    @Test
    void modulesAreConfirmed() {
        StringBuilder table = new StringBuilder();
        for (double share : new double[]{1.0D, 0.5D, 0.25D}) {
            for (double noise : new double[]{0.0D, 0.02D, 0.05D, 0.1D}) {
                for (int[] f : FIGHTS) {
                    int keys = 0;
                    int positions = 0;
                    int after = 0;
                    for (int seed = 0; seed < 20; seed++) {
                        JumpKeyDuel.Hand hand = module(share, noise);
                        JumpKeyDuel.Result res = JumpKeyDuel.run(seed, hand, true, KNOCKBACKS, f[0], f[1], LIFT);
                        keys += res.confirmed > 0 ? 1 : 0;
                        after += Math.max(0, res.confirmedAfter);
                        positions += JumpKeyDuel.run(seed, hand, false, KNOCKBACKS, f[0], f[1], LIFT).confirmed > 0
                                ? 1 : 0;
                    }
                    table.append(String.format(Locale.ROOT, "resets %.0f %%, random jumps %.2f, a hit every %d+ ticks: "
                            + "VelocityI %d/20 after %d knockbacks, without keys %d/20%n", 100.0D * share, noise, f[0],
                            keys, after / Math.max(1, keys), positions));
                    if (share == 1.0D || share == 0.5D && noise <= 0.02D || noise == 0.0D) {
                        assertEquals(20, keys, table.toString());
                    }
                }
            }
        }
        System.out.print(table);
    }

    /** A server whose knockback lifts more than a jump: 1.21.2+ keeps the faster motion, so no position shows it. */
    @Test
    void aModuleIsSeenWhereTheKnockbackHidesTheJump() {
        for (int seed = 0; seed < 10; seed++) {
            JumpKeyDuel.Result res = JumpKeyDuel.run(seed, module(1.0D, 0.02D), true, KNOCKBACKS, 14, 11, 0.435D);
            assertTrue(res.confirmed > 0, "seed " + seed);
        }
    }
}
