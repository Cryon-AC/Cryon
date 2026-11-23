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
 * VelocityE on a simulated 1.8.9 client standing on flat ground, knocked back every 40 ticks. A jump-reset module jumps
 * in the knockback tick; a human anticipating the hit jumps up to 3 ticks early, in the tick, or too late.
 */
class JumpResetTest {

    private static final int SELF = 7;
    private static final double GROUND = 64.0D;
    private static final int KNOCKBACKS = 100;

    /** {@code jumpOffset} per knockback: ticks relative to the knockback tick (negative early, 0 exact, null none). */
    private interface Jumper {
        Integer offset(int knockback);
    }

    private static long[] run(Jumper jumper) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] result = new long[3];
        VelocityChecks velocity = new VelocityChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.VELOCITY_E) {
                result[0]++;
                if (v.confirmed) {
                    result[1]++;
                }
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
        double z = 0.0D;
        double mx = 0.0D;
        double my = 0.0D;
        double mz = 0.0D;
        boolean onGround = true;
        short id = -1;
        long t = 0;
        int jumpAt = Integer.MIN_VALUE;
        for (int tick = 0; tick < 40 * KNOCKBACKS + 40; tick++) {
            t += 50_000_000L;
            int phase = tick % 40;
            boolean knockback = phase == 20 && tick / 40 < KNOCKBACKS;
            if (phase == 10) {
                Integer off = jumper.offset(tick / 40);
                jumpAt = off == null ? Integer.MIN_VALUE : tick + 10 + off;
            }
            short before = id--;
            short after = id--;
            ctx.serverTransaction(t, 0, before, false);
            if (knockback) {
                // 0.4 along x, 0.36 up (S12 in 1/8000 blocks per tick).
                ctx.serverEntityVelocity(0, SELF, 3200, 2880, 0);
                mx = 0.4D;
                my = 0.36D;
                mz = 0.0D;
            }
            ctx.serverTransaction(t, 0, after, false);
            ctx.clientTransaction(t, 0, before, true);
            ctx.clientTransaction(t, 0, after, true);
            if (tick == jumpAt && onGround) {
                // EntityLivingBase.jump replaces the vertical motion, also a knockback's.
                my = 0.41999998688697815D;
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
            z += mz;
            if (y <= GROUND) {
                y = GROUND;
                my = 0.0D;
                onGround = true;
            } else {
                onGround = false;
            }
            double friction = wasOnGround ? 0.6D * 0.91D : 0.91D;
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
            ctx.clientFlying(t, true, x, y, z, true, 0.0F, 0.0F, onGround);
        }
        velocity.drain(open);
        result[2] = velocity.jumpResets();
        return result;
    }

    @Test
    void jumpResetModuleFails() {
        // Drip Legit: jumps in the knockback tick about half the time, never early.
        Random r = new Random(1);
        long[] res = run(k -> r.nextBoolean() ? 0 : null);
        assertTrue(res[2] >= 20, "resets " + res[2]);
        assertTrue(res[1] >= 5, "confirmed " + res[1]);
    }

    @Test
    void anticipatingHumanPasses() {
        // Aiming at the knockback tick with an error of up to 3 ticks either way: early misses come with the hits.
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            long[] res = run(k -> r.nextInt(7) - 3);
            assertEquals(0, res[0], "seed " + seed);
        }
    }

    @Test
    void accurateHumanPasses() {
        // A very good jump-resetter: 60 % in the tick, 20 % one tick early, 20 % one tick late.
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            long[] res = run(k -> {
                int v = r.nextInt(10);
                return v < 6 ? 0 : v < 8 ? -1 : 1;
            });
            assertTrue(res[2] > 20, "resets " + res[2]);
            assertEquals(0, res[1], "seed " + seed);
        }
    }

    @Test
    void noJumpsNoFailures() {
        long[] res = run(k -> null);
        assertEquals(0, res[0]);
        assertEquals(0, res[2]);
    }
}
