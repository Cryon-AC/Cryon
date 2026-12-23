package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Heap the velocity checks allocate per knockback on the network thread and in the drain: a player knocked back
 * every 12 ticks in open air (first tick, ten air ticks after it followed by VelocityC/H/J, landing), measured as the
 * difference between a context with and without {@link VelocityChecks}.
 */
class VelocityAllocationTest {

    private static final long MS = 1_000_000L;
    private static final MotionView OPEN_AIR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    private static final CheckConfig CONFIG = CheckConfig.defaults();

    @Test
    void knockbacksAllocateNothingOnceWarm() {
        int knockbacks = 5_000;
        // Warm up until the JIT has compiled the paths (an interpreted frame allocates what a compiled one does not),
        // then take the lowest of three rounds each.
        for (int i = 0; i < 4; i++) {
            run(true, knockbacks);
            run(false, knockbacks);
        }
        long with = Long.MAX_VALUE;
        long without = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            with = Math.min(with, run(true, knockbacks));
            without = Math.min(without, run(false, knockbacks));
        }
        double perKnockback = (double) (with - without) / knockbacks;
        System.out.printf("VelocityChecks: %.1f B per knockback (%d B with, %d B without)%n", perKnockback, with,
                without);
        assertTrue(perKnockback < 16.0D, "VelocityChecks allocates " + perKnockback + " B per knockback");
    }

    /** Bytes the current thread allocated for {@code knockbacks} knockbacks. */
    private static long run(boolean withChecks, int knockbacks) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        VelocityChecks checks = new VelocityChecks(() -> CONFIG, v -> { });
        if (withChecks) {
            ctx.addTickListener(checks);
            ctx.addAttackListener(checks);
            ctx.addMotionListener(checks);
            ctx.addItemUseListener(checks);
        } else {
            // The listener lists dispatched every tick, so that only the checks' own allocation is measured.
            ctx.addTickListener((p, n) -> { });
            ctx.addAttackListener((p, a) -> { });
        }
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        ctx.serverJoinGame(0, 7);
        short tx = -1;
        double x = 0.0D;
        double y = 64.0D;
        double z = 0.0D;
        long t = MS;
        // Settle the join and a few ground ticks first.
        for (int i = 0; i < 5; i++) {
            ctx.serverTransaction(t, 0, tx, false);
            ctx.clientTransaction(t, 0, tx, true);
            tx--;
            ctx.clientFlying(t, true, x, y, z, true, 0.0F, 0.0F, true);
            t += 50 * MS;
        }
        long before = mx.getThreadAllocatedBytes(tid);
        for (int k = 0; k < knockbacks; k++) {
            // Knockback 0.4 along x, 0.36 up; the transactions right before and after it.
            ctx.serverTransaction(t, 0, tx, false);
            short pre = tx--;
            ctx.serverEntityVelocity(t, 7, 3200, 2880, 0);
            ctx.serverTransaction(t, 0, tx, false);
            short post = tx--;
            ctx.clientTransaction(t + 20 * MS, 0, pre, true);
            ctx.clientTransaction(t + 20 * MS, 0, post, true);
            double mx0 = 0.4D;
            double my0 = 0.36D;
            // The knockback finds the player on the ground (the settling ticks and the last landing).
            boolean ground = true;
            for (int tick = 0; tick < 12; tick++) {
                // moveEntityWithHeading: friction from onGround before the move, gravity after it.
                double friction = ground ? (double) (0.6F * 0.91F) : (double) 0.91F;
                x += mx0;
                y += my0;
                if (y <= 64.0D) {
                    y = 64.0D;
                    my0 = 0.0D;
                    ground = true;
                } else {
                    ground = false;
                }
                mx0 *= friction;
                my0 = (my0 - 0.08D) * (double) 0.98F;
                if (Math.abs(mx0) < 0.005D) {
                    mx0 = 0.0D;
                }
                if (Math.abs(my0) < 0.005D) {
                    my0 = 0.0D;
                }
                ctx.clientFlying(t + 20 * MS, true, x, y, z, true, 0.0F, 0.0F, ground);
                if (withChecks) {
                    checks.drain(OPEN_AIR);
                }
                t += 50 * MS;
                ctx.serverTransaction(t, 0, tx, false);
                ctx.clientTransaction(t + 20 * MS, 0, tx, true);
                tx--;
                if (tx < -30_000) {
                    tx = -1;
                }
            }
        }
        return mx.getThreadAllocatedBytes(tid) - before;
    }
}
