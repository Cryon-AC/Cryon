package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAuraL: the attacker stands at (0.5, 64, 0.5) looking along +x at a guard at (3.5, 64, 0.5); the clone goes
 * 0.5 behind the guard, at (4.0, 64, 0.5).
 */
class GuardCloneChecksTest {

    private static final long MS = 1_000_000L;
    private static final int GUARD = 7;
    private static final int CLONE = 9_000;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final CheckConfig config = CheckConfig.defaults().with(CheckType.KILLAURA_L,
            CheckConfig.KILLAURA_L_SETTINGS.withEnabled(true));
    private final GuardCloneChecks checks = new GuardCloneChecks(() -> config, raised::add, null,
            EntityWallChecks.Occluders.PACKETS_ONLY);
    private final List<int[]> moves = new ArrayList<>();
    private final GuardCloneChecks.Writer writer = new GuardCloneChecks.Writer() {
        @Override
        public void move(int entityId, int dx, int dy, int dz, float yaw, float pitch, boolean onGround) {
            moves.add(new int[]{0, dx, dy, dz});
        }

        @Override
        public void teleport(int entityId, int fx, int fy, int fz, float yaw, float pitch, boolean onGround) {
            moves.add(new int[]{1, fx, fy, fz});
        }

        @Override
        public void hitJudged(int verdict, long nanos) {
            verdicts.add(verdict);
        }
    };
    private long now;
    private short nextTransaction = -1;
    private double x = 0.5;
    private double z = 0.5;
    private float yaw = -90F;
    private final List<Integer> verdicts = new ArrayList<>();

    GuardCloneChecksTest() {
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverSpawnPlayer(now, GUARD, 112, 64 * 32, 16);
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    private void roundTrip() {
        short id = nextTransaction--;
        ctx.serverTransaction(now += MS, 0, id, false);
        ctx.clientTransaction(now += MS, 0, id, true);
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, x, 64, z, true, yaw, 0F, true);
    }

    /** Turns to look at (x, z) at pitch 0 and holds it for two ticks. */
    private void lookAt(double tx, double tz) {
        yaw = (float) -Math.toDegrees(Math.atan2(tx - x, tz - z));
        tick();
        tick();
    }

    /** Spawns the clone at a fixed position (1/32 blocks) and lets the client show it there. */
    private void spawnAt(int fx, int fz) {
        checks.spawned(ctx, CLONE, GUARD, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, fx, 64 * 32, fz, yaw, 0F, writer);
        roundTrip();
    }

    private void settle() {
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    /** Spawns the clone where {@link GuardCloneChecks#place} puts it and lets the client show it there. */
    private void spawnBehind() {
        double[] at = new double[3];
        assertTrue(checks.place(ctx, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, GUARD, at));
        assertEquals(4.0D, at[0], 1e-9);
        assertEquals(64.0D, at[1], 1e-9);
        assertEquals(0.5D, at[2], 1e-9);
        checks.spawned(ctx, CLONE, GUARD, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, GuardCloneChecks.fixed(at[0]),
                GuardCloneChecks.fixed(at[1]), GuardCloneChecks.fixed(at[2]), -90F, 0F, writer);
        settle();
    }

    /** True if the hit was dropped (proven hidden), false if it goes to the guard. */
    private boolean lastDropped;

    private void hit() {
        now += MS;
        assertTrue(checks.isClone(CLONE, now));
        lastDropped = checks.cloneAttacked(ctx, now);
    }

    @Test
    void hitOnTheHiddenCloneFailsAndTheSecondConfirms() {
        spawnBehind();
        hit();
        hit();
        assertEquals(2, checks.judged());
        assertEquals(2, checks.failures());
        assertTrue(lastDropped, "a proven hidden hit never reaches the server");
        assertEquals(CheckType.KILLAURA_L, raised.get(0).check);
        assertTrue(raised.get(0).detail.contains("hidden behind the guard"), raised.get(0).detail);
        assertFalse(raised.get(0).confirmed);
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void hitOnAPeekingCloneUnderTheCrosshairPasses() {
        // Beside the guard instead of behind it, and the look is on it: a vanilla client's mouse-over holds the clone.
        lookAt(3.5, 2.0);
        spawnAt(112, 64);
        hit();
        assertFalse(lastDropped, "a hit a vanilla client could make goes to the guard");
        assertEquals(0, checks.judged(), "judged at the flying packet that ends the hit's tick");
        tick();
        assertEquals(1, checks.judged());
        assertEquals(1, checks.openHits());
        assertEquals(0, checks.failures());
        assertEquals(java.util.Collections.singletonList(GuardCloneChecks.OPEN), verdicts);
        assertTrue(raised.isEmpty());
    }

    @Test
    void hitOnACloneBeyondReachNeverReachesTheGuard() {
        // Review 2026-12-21: a hit on a peeking clone 5.5 blocks away went to the guard unjudged.
        lookAt(6.0, 2.0);
        spawnAt(192, 64);
        hit();
        assertTrue(lastDropped, "beyond reach on every box: dropped");
        assertEquals(1, checks.beyondReachHits());
    }

    @Test
    void hitOnACloneAtTheEdgeOfReachGoesToTheGuard() {
        // Peeking out beside the guard at (3.6875, 2.0): its grown box is 2.7875 along x and 1.1 along z from the eye,
        // 2.997 blocks, inside reach.
        lookAt(3.6875, 2.0);
        spawnAt(118, 64);
        hit();
        assertFalse(lastDropped);
        assertEquals(0, checks.beyondReachHits());
    }

    @Test
    void hitAimedThroughTheGuardAtAPeekingCloneFails() {
        // The attacker steps closer; the clone peeks out beside the guard (its +z side is visible), but the look runs
        // through the guard to the clone's middle: a vanilla client would have hit the guard.
        x = 1.0;
        lookAt(4.0, 0.84);
        spawnAt(128, 27);
        hit();
        assertFalse(lastDropped, "not hidden on every line of sight: the hit goes to the guard");
        assertEquals(0, checks.failures());
        tick();
        assertEquals(1, checks.aimedThrough());
        assertEquals(1, checks.failures());
        assertEquals(java.util.Collections.singletonList(GuardCloneChecks.AIMED), verdicts);
        assertTrue(raised.get(0).detail.contains("aimed through the guard"), raised.get(0).detail);
        hit();
        tick();
        assertEquals(2, checks.failures());
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void hitOnACloneNoLookRayReachesFails() {
        // Beside the guard, but the look goes straight ahead past it: the mouse-over never holds the clone.
        spawnAt(112, 64);
        hit();
        tick();
        assertEquals(1, checks.missedHits());
        assertEquals(1, checks.failures());
        assertEquals(java.util.Collections.singletonList(GuardCloneChecks.MISSED), verdicts);
        assertTrue(raised.get(0).detail.contains("no look ray"), raised.get(0).detail);
    }

    @Test
    void hitBeforeATeleportAnswerIsNotJudgedAlongTheLook() {
        lookAt(3.5, 2.0);
        spawnAt(112, 64);
        ctx.serverPlayerPosLook(now += MS, x, 64, z, yaw, 0F, 0);
        hit();
        ctx.clientFlying(now += MS, true, x, 64, z, true, yaw, 0F, false);
        tick();
        assertEquals(0, checks.judged());
        assertEquals(java.util.Collections.singletonList(GuardCloneChecks.UNJUDGED), verdicts);
        assertTrue(raised.isEmpty());
    }

    @Test
    void cloneMovesWithTheGuardInTheSameFlush() {
        spawnBehind();
        moves.clear();
        // The guard steps half a block sideways; the platform writes the guard's move, then calls guardMoved.
        ctx.serverEntityRelativeMove(now += MS, GUARD, 0, 0, 16, true);
        checks.guardMoved(ctx);
        assertEquals(1, moves.size(), "the clone's move follows the guard's at once, not at the next client tick");
        double[] at = new double[3];
        assertTrue(checks.place(ctx, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, GUARD, at));
        assertEquals(GuardCloneChecks.fixed(at[0]), 128 + moves.get(0)[1]);
        assertEquals(GuardCloneChecks.fixed(at[2]), 16 + moves.get(0)[3]);
        tick();
        assertEquals(1, moves.size(), "nothing left to move at the tick");
    }

    @Test
    void cloneFollowsTheAttackersLineOfSightEveryTick() {
        spawnBehind();
        moves.clear();
        z = 1.5; // the attacker steps 1 block sideways
        tick();
        assertEquals(1, moves.size());
        int[] m = moves.get(0);
        assertEquals(0, m[0]);
        double[] at = new double[3];
        assertTrue(checks.place(ctx, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, GUARD, at));
        assertEquals(GuardCloneChecks.fixed(at[0]), 128 + m[1]);
        assertEquals(GuardCloneChecks.fixed(at[2]), 16 + m[3]);
        settle();
        hit();
        assertEquals(1, checks.failures(), "still hidden after following the attacker: judged " + checks.judged() + " open " + checks.openHits() + " moves " + moves.size());
    }

    @Test
    void removedCloneStillCountsLateHitsThenStops() {
        spawnBehind();
        checks.removed(ctx, now, CLONE + 1);
        assertTrue(checks.active(), "an older clone's removal does not end this one");
        checks.removed(ctx, now, CLONE);
        assertFalse(checks.active());
        assertTrue(checks.isClone(CLONE, now + GuardCloneChecks.LATE_NANOS));
        assertFalse(checks.isClone(CLONE, now + GuardCloneChecks.LATE_NANOS + 1));
        assertFalse(checks.isClone(CLONE + 1, now));
    }

    @Test
    void disabledCheckNeverFails() {
        GuardCloneChecks off = new GuardCloneChecks(CheckConfig::defaults, raised::add, null,
                EntityWallChecks.Occluders.PACKETS_ONLY);
        ctx.addTickListener(off);
        off.spawned(ctx, CLONE, GUARD, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, 128, 64 * 32, 16, -90F, 0F, writer);
        settle();
        off.cloneAttacked(ctx, now);
        assertEquals(0, off.failures());
        assertEquals(1, off.hits());
        assertTrue(raised.isEmpty());
    }

    @Test
    void staffTestCountsProofsWithTheCheckOffAndReportsNothing() {
        GuardCloneChecks off = new GuardCloneChecks(CheckConfig::defaults, raised::add, null,
                EntityWallChecks.Occluders.PACKETS_ONLY);
        ctx.addTickListener(off);
        off.spawned(ctx, CLONE, GUARD, GuardCloneChecks.Mode.BEHIND_GUARD, 0.5D, 128, 64 * 32, 16, -90F, 0F, writer);
        off.markTest();
        settle();
        off.cloneAttacked(ctx, now);
        off.cloneAttacked(ctx, now);
        assertEquals(2, off.provenHidden());
        assertEquals(0, off.failures());
        assertTrue(raised.isEmpty());
    }

    @Test
    void behindAttackerHitFromBehindFails() {
        double[] at = new double[3];
        assertTrue(checks.place(ctx, GuardCloneChecks.Mode.BEHIND_ATTACKER, 0.5D, GUARD, at));
        assertEquals(0.5D - GuardCloneChecks.ATTACKER_DISTANCE, at[0], 1e-6); // looking +x: behind is -x
        checks.spawned(ctx, CLONE, GUARD, GuardCloneChecks.Mode.BEHIND_ATTACKER, 0.5D, GuardCloneChecks.fixed(at[0]),
                GuardCloneChecks.fixed(at[1]), GuardCloneChecks.fixed(at[2]), -90F, 0F, writer);
        settle();
        hit();
        assertEquals(1, checks.failures());
        assertTrue(raised.get(0).detail.contains("behind its back"), raised.get(0).detail);
    }

    /**
     * Every line from the eye that reaches the clone's box (grown by the collision border) enters the guard's grown box
     * strictly earlier: random eyes and guards, level and from above or below, 0.05-1.5 blocks deep.
     */
    @Test
    void placementIsAlwaysHiddenBehindTheGuard() {
        Random r = new Random(189);
        double[] at = new double[3];
        int rays = 0;
        for (int n = 0; n < 4000; n++) {
            double ex = r.nextDouble() * 10 - 5;
            double ez = r.nextDouble() * 10 - 5;
            double gx = r.nextDouble() * 10 - 5;
            double gz = r.nextDouble() * 10 - 5;
            double gy = 64;
            double ey = gy + (n % 4 == 0 ? r.nextDouble() * 8 - 4 : r.nextDouble() * 2.0 - 0.1) ;
            double depth = 0.05 + r.nextDouble() * 1.45;
            // The border of the 1.8 pick, and none as from 1.9.
            double b = n % 2 == 0 ? Aabb.COLLISION_BORDER : 0.0D;
            if (!GuardCloneChecks.behindGuard(ex, ey, ez, gx, gy, gz, depth, b, at)) {
                continue;
            }
            double[] guard = {gx - 0.3 - b, gy - b, gz - 0.3 - b, gx + 0.3 + b, gy + 1.8 + b, gz + 0.3 + b};
            double[] clone = {at[0] - 0.3 - b, at[1] - b, at[2] - 0.3 - b, at[0] + 0.3 + b, at[1] + 1.8 + b,
                    at[2] + 0.3 + b};
            for (int k = 0; k < 50; k++) {
                double px = clone[0] + r.nextDouble() * (clone[3] - clone[0]);
                double py = clone[1] + r.nextDouble() * (clone[4] - clone[1]);
                double pz = clone[2] + r.nextDouble() * (clone[5] - clone[2]);
                double dx = px - ex;
                double dy = py - ey;
                double dz = pz - ez;
                double tc = entry(ex, ey, ez, dx, dy, dz, clone);
                double tg = entry(ex, ey, ez, dx, dy, dz, guard);
                assertTrue(tc >= 0, "the ray reaches the clone");
                assertTrue(tg >= 0 && tg < tc, () -> String.format("eye (%.3f %.3f %.3f) guard (%.3f %.3f %.3f)"
                        + " depth %.3f: guard %.5f, clone %.5f", ex, ey, ez, gx, gy, gz, depth, tg, tc));
                rays++;
            }
        }
        assertTrue(rays > 100_000, "rays: " + rays);
    }

    /** Ray parameter at which the ray from e along d enters the box, -1 if it misses (d spans 0..1). */
    private static double entry(double ex, double ey, double ez, double dx, double dy, double dz, double[] box) {
        double lo = 0;
        double hi = 1;
        double[] o = {ex, ey, ez};
        double[] d = {dx, dy, dz};
        for (int a = 0; a < 3; a++) {
            if (Math.abs(d[a]) < 1e-12) {
                if (o[a] < box[a] || o[a] > box[a + 3]) {
                    return -1;
                }
                continue;
            }
            double t1 = (box[a] - o[a]) / d[a];
            double t2 = (box[a + 3] - o[a]) / d[a];
            lo = Math.max(lo, Math.min(t1, t2));
            hi = Math.min(hi, Math.max(t1, t2));
        }
        return lo <= hi ? lo : -1;
    }
}
