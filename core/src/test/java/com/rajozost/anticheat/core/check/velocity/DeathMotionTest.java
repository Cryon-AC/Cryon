package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A player knocked back dies in the air: {@code S19} status 3 makes the 1.8.9 client run {@code EntityPlayer.onDeath},
 * which replaces its motion (0.1 up, 0.1 along {@code attackedAtYaw + rotationYaw}) and blocks its input until it
 * respawns. Without the death the movement checks see a move that does not follow from the knockback (the live
 * SpeedB/VelocityC flags at death); with it they judge nothing until the respawn has been applied.
 */
class DeathMotionTest {

    private static final int SELF = 7;
    private static final double GROUND = 64.0D;

    private static List<CheckType> run(boolean announceDeath) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        List<CheckType> failed = new ArrayList<>();
        SpeedChecks speed = new SpeedChecks(CheckConfig::defaults, v -> failed.add(v.check));
        VelocityChecks velocity = new VelocityChecks(CheckConfig::defaults, v -> failed.add(v.check));
        MotionView open = (a, b, c, d, e, f, acked) -> true;
        ctx.addTickListener(speed);
        ctx.addMotionListener(speed);
        ctx.addTickListener(velocity);
        ctx.addMotionListener(velocity);
        ctx.addAttackListener(velocity);
        ctx.addTickListener((p, n) -> {
            speed.drain(open);
            velocity.drain(open);
        });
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
        for (int tick = 0; tick < 40; tick++) {
            t += 50_000_000L;
            List<Runnable> server = new ArrayList<>();
            boolean knockback = tick == 3;
            boolean death = tick == 6;
            if (knockback) {
                // A 0.3/0.3 knockback: the death motion then points off every key direction of yaw 0.
                server.add(() -> ctx.serverEntityVelocity(0, SELF, 2400, 3360, 2400));
                mx = 0.3D;
                my = 0.42D;
                mz = 0.3D;
            }
            if (death) {
                if (announceDeath) {
                    server.add(() -> ctx.serverSelfDeath(0));
                }
                // EntityPlayer.onDeath with attackedAtYaw 0 and rotationYaw 0.
                my = 0.10000000149011612D;
                mx = -(double) (float) Math.cos(0.0D) * 0.1F;
                mz = -(double) (float) Math.sin(0.0D) * 0.1F;
            }
            if (tick == 30) {
                server.add(() -> ctx.serverRespawn(0));
            }
            short before = id--;
            short after = id--;
            ctx.serverTransaction(t, 0, before, false);
            for (Runnable r : server) {
                r.run();
            }
            ctx.serverTransaction(t, 0, after, false);
            ctx.clientTransaction(t, 0, before, true);
            ctx.clientTransaction(t, 0, after, true);

            // No input: the player stands still, or is dead.
            if (Math.abs(mx) < 0.005D) {
                mx = 0.0D;
            }
            if (Math.abs(mz) < 0.005D) {
                mz = 0.0D;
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
        speed.drain(open);
        velocity.drain(open);
        return failed;
    }

    @Test
    void deathMotionIsNotJudged() {
        List<CheckType> failed = run(true);
        assertTrue(failed.isEmpty(), failed.toString());
    }

    @Test
    void withoutTheDeathTheChecksFail() {
        // The failure the exemption removes: the live SpeedB and VelocityC flags at death.
        List<CheckType> failed = run(false);
        assertTrue(failed.contains(CheckType.VELOCITY_C), failed.toString());
        assertTrue(failed.contains(CheckType.SPEED_B), failed.toString());
    }

    @Test
    void deadOnlyFromTheDeathUntilTheRespawnIsApplied() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ctx.serverJoinGame(0, SELF);
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.serverSelfDeath(0);
        assertFalse(ctx.possiblyDead(0));
        assertTrue(ctx.possiblyDead(1));
        ctx.serverTransaction(0, 0, (short) -2, false);
        ctx.serverRespawn(0);
        assertTrue(ctx.possiblyDead(2));
        assertFalse(ctx.possiblyDead(3));
        assertFalse(ctx.possiblyDead(4));
        assertEquals(false, ctx.possiblyDead(1));
    }
}
