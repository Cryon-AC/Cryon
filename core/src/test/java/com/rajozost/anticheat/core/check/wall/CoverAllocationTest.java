package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.LineOfSight;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Heap the line-of-sight proofs allocate per attack (WallB, WallE) and per dig (InteractA) of a vanilla player who has
 * another player or a wall partly in the way, so every proof has to split its target.
 */
class CoverAllocationTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int COVER = 8;
    private static final CheckConfig CONFIG = CheckConfig.defaults();
    /** Below one proof's scratch (336 bytes), above what a JIT may leave of the listener loops' iterators. */
    private static final double MOST = 200.0D;

    /** Lowest bytes per call of three measured rounds, after the JIT has compiled the path. */
    private static double bytesPerCall(IntConsumer calls, int count) {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        for (int i = 0; i < 6; i++) {
            calls.accept(count);
        }
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long before = mx.getThreadAllocatedBytes(tid);
            calls.accept(count);
            least = Math.min(least, mx.getThreadAllocatedBytes(tid) - before);
        }
        return (double) least / count;
    }

    /** The attacker at (0.5, 64, 0.5) looks past a player at (1.75, 0.2) at a target at (3.5, 0.5). */
    private static final class Fight {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final EntityWallChecks checks = new EntityWallChecks(() -> CONFIG, raised::add);
        final float yaw = (float) -Math.toDegrees(Math.atan2(3.0D, 0.4D));
        long now;

        Fight(boolean withChecks) {
            if (withChecks) {
                ctx.addListeners(checks);
            } else {
                ctx.addAttackListener((p, a) -> { });
                ctx.addTickListener((p, n) -> { });
            }
            ctx.serverJoinGame(now, 1);
            ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, yaw, 0F, 0);
            ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, yaw, 0F, false);
            ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
            ctx.serverSpawnPlayer(now, COVER, 56, 64 * 32, 6);
            ctx.serverTransaction(now += MS, 0, (short) -1, false);
            ctx.clientTransaction(now += MS, 0, (short) -1, true);
            for (int i = 0; i < 5; i++) {
                ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
            }
        }

        void attacks(int count) {
            for (int i = 0; i < count; i++) {
                ctx.clientSwing(now += MS);
                ctx.clientAttack(now += MS, TARGET);
                ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
            }
        }
    }

    @Test
    void anAttackPastAnotherPlayerAllocatesNothing() {
        Fight with = new Fight(true);
        Fight without = new Fight(false);
        double perAttack = bytesPerCall(with::attacks, 5_000) - bytesPerCall(without::attacks, 5_000);
        System.out.printf("WallB and WallE: %.1f B per attack past another player%n", perAttack);
        assertTrue(with.raised.isEmpty(), with.raised.toString());
        assertEquals(45_000, with.checks.judged(), "WallB judged every attack");
        assertEquals(45_000, with.checks.aimedJudged(), "WallE judged every attack");
        assertTrue(perAttack < MOST, perAttack + " B per attack");
    }

    /** The eye at (0.5, 65.62, 0.5), a wall at x = 2 that ends at z = 0, the dug block half behind its edge. */
    @Test
    void aDigPastTheEdgeOfAWallAllocatesNothing() {
        BlockView wall = (x, y, z, acked) -> x == 2 && z >= 0 && y >= 64 && y <= 67;
        double[] eye = {0.499, 65.619, 0.499, 0.501, 65.621, 0.501};
        double[] block = {3.0, 65.0, -1.0, 4.0, 66.0, 0.0};
        double[] hidden = {3.0, 65.0, 0.0, 4.0, 66.0, 1.0};
        LineOfSight sight = new LineOfSight();
        assertNotNull(sight.hiddenByBlocks(eye, hidden, wall, 0L));
        double perDig = bytesPerCall(count -> {
            for (int i = 0; i < count; i++) {
                assertNull(sight.hiddenByBlocks(eye, block, wall, 0L));
            }
        }, 5_000);
        System.out.printf("InteractA: %.1f B per dig past the edge of a wall%n", perDig);
        assertTrue(perDig < MOST, perDig + " B per dig");
    }
}
