package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityI in a simulated duel on flat ground: a knockback every 14-25 ticks (0.4 sideways, 0.36 up), so the client
 * lands between hits. Humans aim their jump at the knockback tick and miss by a tick as often as they hit it, or hold
 * the jump key now and then (bunny hops); a jump-reset module jumps in the tick the knockback arrives and adds random
 * jumps in the fight so that VelocityE sees early ones.
 */
class JumpTimingTest {

    private static final int SELF = 7;
    private static final double GROUND = 64.0D;
    private static final int KNOCKBACKS = 300;

    /** Whether the client presses jump in this tick; {@code toKnockback}: ticks until the next knockback (0: now). */
    private interface Jumper {
        boolean jump(int toKnockback, int sinceKnockback, Random r);
    }

    /** {failed I, confirmed I, confirmed E, resets, ground knockbacks}. */
    static long[] run(long seed, Jumper jumper) {
        Random r = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] result = new long[6];
        VelocityChecks velocity = new VelocityChecks(() -> CONFIG, v -> {
            if (v.check == CheckType.VELOCITY_I) {
                result[0]++;
                if (v.confirmed) {
                    result[1]++;
                }
            } else if (v.check == CheckType.VELOCITY_E && v.confirmed) {
                result[2]++;
            }
        });
        MotionView open = (a, b, c, d, e, f, acked) -> true;
        ctx.addTickListener(velocity);
        ctx.addMotionListener(velocity);
        ctx.addAttackListener(velocity);
        ctx.addTickListener((p, n) -> velocity.drain(open));
        ctx.serverJoinGame(0, SELF);

        double x = 0.0D;
        double y = GROUND;
        double mx = 0.0D;
        double my = 0.0D;
        boolean onGround = true;
        short id = -1;
        long t = 0;
        double sentX = 0.0D;
        double sentY = 0.0D;
        int unsent = 0;
        int next = 30;
        int since = 1000;
        int knockbacks = 0;
        while (knockbacks < KNOCKBACKS) {
            t += 50_000_000L;
            boolean knockback = next == 0;
            short before = id--;
            short after = id--;
            ctx.serverTransaction(t, 0, before, false);
            if (knockback) {
                ctx.serverEntityVelocity(0, SELF, 3200, 2880, 0);
                mx = 0.4D;
                my = 0.36D;
                knockbacks++;
                since = 0;
                if (onGround) {
                    result[4]++;
                }
            }
            ctx.serverTransaction(t, 0, after, false);
            ctx.clientTransaction(t, 0, before, true);
            ctx.clientTransaction(t, 0, after, true);
            if (onGround && jumper.jump(next, since, r)) {
                // EntityLivingBase.jump replaces the vertical motion, also a knockback's.
                my = 0.41999998688697815D;
                if (knockback) {
                    result[3]++;
                }
            }
            if (Math.abs(mx) < 0.005D) {
                mx = 0.0D;
            }
            if (Math.abs(my) < 0.005D) {
                my = 0.0D;
            }
            boolean wasOnGround = onGround;
            x += mx;
            y += my;
            if (y <= GROUND) {
                y = GROUND;
                my = 0.0D;
                onGround = true;
            } else {
                onGround = false;
            }
            mx *= wasOnGround ? 0.6D * 0.91D : 0.91D;
            my = (my - 0.08D) * 0.98D;
            // EntityPlayerSP: standing still it leaves the position out, all but every 20th.
            boolean moved = (x - sentX) * (x - sentX) + (y - sentY) * (y - sentY) > 9.0E-4D || ++unsent >= 20;
            if (moved) {
                sentX = x;
                sentY = y;
                unsent = 0;
            }
            ctx.clientFlying(t, moved, x, y, 0.0D, true, 0.0F, 0.0F, onGround);
            if (knockback) {
                next = 14 + r.nextInt(12);
            } else {
                next--;
            }
            since++;
        }
        velocity.drain(open);
        result[5] = Math.round(velocity.jumpTimingLowestLog() * 100.0D);
        return result;
    }

    private static final CheckConfig CONFIG = CheckConfig.defaults();

    /** A human aiming at the knockback tick: {@code offset} drawn once per knockback (null: no attempt). */
    private static Jumper anticipating(java.util.function.Function<Random, Integer> offset) {
        int[] aim = {Integer.MIN_VALUE};
        return (to, since, r) -> {
            if (since == 1) {
                // Decided after the previous knockback, for the next one.
                Integer o = offset.apply(r);
                aim[0] = o == null ? Integer.MIN_VALUE : o;
            }
            return aim[0] != Integer.MIN_VALUE && -to == aim[0];
        };
    }

    /** Holds the jump key in stretches (bunny hops), as {@code MovementSimulation}'s walk does. */
    private static Jumper bunnyHops(double held) {
        boolean[] key = {false};
        return (to, since, r) -> {
            if (r.nextInt(10) == 0) {
                key[0] = r.nextDouble() < held;
            }
            return key[0];
        };
    }

    private static Jumper module(double chance, double noise) {
        return (to, since, r) -> to == 0 ? r.nextDouble() < chance : since < 30 && r.nextDouble() < noise;
    }

    /** The lowest binomial tail a human may reach, in hundredths of a decade: four decades short of the margin. */
    private static final long HUMAN_FLOOR = -200L;

    @Test
    void anticipatingHumansNeverFail() {
        for (int seed = 0; seed < 300; seed++) {
            // A very good jump-resetter: 60 % in the tick, 20 % one tick early, 20 % late.
            long[] accurate = run(seed, anticipating(r -> {
                int v = r.nextInt(10);
                return v < 6 ? 0 : v < 8 ? -1 : 1;
            }));
            assertEquals(0, accurate[0], "accurate, seed " + seed);
            // Aiming with an error of up to 3 ticks either way.
            long[] rough = run(seed, anticipating(r -> r.nextInt(7) - 3));
            assertEquals(0, rough[0], "rough, seed " + seed);
            assertTrue(accurate[5] > HUMAN_FLOOR && rough[5] > HUMAN_FLOOR, "headroom, seed " + seed);
        }
    }

    @Test
    void bunnyHoppingHumansNeverFail() {
        for (int seed = 0; seed < 100; seed++) {
            for (double held : new double[]{0.1D, 0.33D, 0.7D}) {
                long[] res = run(seed, bunnyHops(held));
                assertEquals(0, res[0], "held " + held + ", seed " + seed);
                assertTrue(res[5] > HUMAN_FLOOR, "headroom, held " + held + ", seed " + seed);
            }
            // A jump-resetter who also hops now and then.
            Jumper aim = anticipating(r -> {
                int v = r.nextInt(10);
                return v < 6 ? 0 : v < 8 ? -1 : 1;
            });
            Jumper hops = bunnyHops(0.2D);
            long[] mixed = run(seed, (to, since, r) -> aim.jump(to, since, r) | hops.jump(to, since, r));
            assertEquals(0, mixed[0], "mixed, seed " + seed);
            assertTrue(mixed[5] > HUMAN_FLOOR, "headroom, mixed, seed " + seed);
        }
    }

    @Test
    void jumpResetModulesWithRandomJumpsAreConfirmed() {
        StringBuilder table = new StringBuilder();
        for (double noise : new double[]{0.0D, 0.02D, 0.05D, 0.08D, 0.12D, 0.2D}) {
            int confirmedI = 0;
            int confirmedE = 0;
            long resets = 0;
            long ground = 0;
            for (int seed = 0; seed < 20; seed++) {
                long[] res = run(seed, module(1.0D, noise));
                confirmedI += res[1] > 0 ? 1 : 0;
                confirmedE += res[2] > 0 ? 1 : 0;
                resets += res[3];
                ground += res[4];
            }
            table.append(String.format("noise %.2f: VelocityI %d/20, VelocityE %d/20, resets %.0f%% of knockbacks "
                    + "(%.0f%% of those on the ground)%n", noise, confirmedI, confirmedE,
                    100.0D * resets / (20.0D * KNOCKBACKS), 100.0D * resets / Math.max(1, ground)));
            if (noise <= 0.08D) {
                assertEquals(20, confirmedI, table.toString());
            }
        }
        System.out.print(table);
    }

    /**
     * A module that resets only a share of the knockbacks: the knockbacks it leaves alone pay no failure back while the
     * window is significant (no pass then). Below about 30 % (or with random jumps) the window is not significant: a
     * human's anticipation is allowed {@link VelocityChecks#I_PEAK} times the rate of the tick before.
     */
    @Test
    void lowRateJumpResetModulesAreConfirmed() {
        StringBuilder table = new StringBuilder();
        for (double chance : new double[]{0.25D, 0.3D, 0.35D, 0.5D}) {
            for (double noise : new double[]{0.0D, 0.05D}) {
                int confirmedI = 0;
                int significant = 0;
                for (int seed = 0; seed < 20; seed++) {
                    long[] res = run(seed, module(chance, noise));
                    confirmedI += res[1] > 0 ? 1 : 0;
                    significant += res[5] < -600L ? 1 : 0;
                }
                table.append(String.format("chance %.2f, noise %.2f: VelocityI %d/20 (significant in %d)%n", chance,
                        noise, confirmedI, significant));
                // Once a window is significant, every reset in it fails and nothing in between passes.
                if (chance >= 0.35D && noise == 0.0D) {
                    assertEquals(20, confirmedI, table.toString());
                }
            }
        }
        System.out.print(table);
    }
}
