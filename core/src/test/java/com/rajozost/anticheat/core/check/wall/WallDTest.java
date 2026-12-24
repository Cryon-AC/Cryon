package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WallD end to end: the player at (0.5, 64, 0.5) attacks a target at (3.5, 64, 0.5) through blocks of
 * {@link ShapedWorld} in the layer x = 2.
 */
class WallDTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    /**
     * At (3.5, 64, 0.906): with the row ending at z = 0 (its last post reaches z 0.625), the near edge of its box is
     * hidden behind the fences and the rest shows past the end.
     */
    private static final int PEEKING_TARGET = 9;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig config = CheckConfig.defaults();
    private final WallChecks checks = new WallChecks(() -> config, raised::add);
    private final ShapedWorld world = new ShapedWorld();
    private float yaw = -90F;
    private long now;
    private long mark;

    WallDTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(now += MS, 0, (short) -1, false);
        ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
        ctx.serverSpawnPlayer(now, PEEKING_TARGET, 112, 64 * 32, 29);
        ctx.serverTransaction(now, 0, (short) -2, false);
        ctx.clientTransaction(now += MS, 0, (short) -1, true);
        ctx.clientTransaction(now, 0, (short) -2, true);
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    private void lookAt(double x, double z) {
        yaw = (float) -Math.toDegrees(Math.atan2(x - 0.5, z - 0.5));
        tick();
        tick();
    }

    private void attack(int target) {
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, target);
        tick();
    }

    private void drain() {
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(world, at, WallChecks.NEVER, ++mark, mark);
        checks.drain(world, at + 50 * MS, WallChecks.NEVER, ++mark, mark);
    }

    private void row(int z0, int z1, int state) {
        for (int y = 64; y <= 65; y++) {
            for (int z = z0; z <= z1; z++) {
                world.set(2, y, z, state);
            }
        }
    }

    @Test
    void attackThroughAFenceRowFailsWallDOnly() {
        row(-3, 4, 85 << 4);
        attack(TARGET);
        attack(TARGET);
        drain();
        assertEquals(2, checks.judged(CheckType.WALL_A));
        assertEquals(0, checks.failures());
        assertEquals(0, checks.failures(CheckType.WALL_C));
        assertEquals(2, checks.judged(CheckType.WALL_D));
        assertEquals(2, checks.failures(CheckType.WALL_D));
        assertEquals(CheckType.WALL_D, raised.get(0).check);
        // The fence posts' near face.
        assertTrue(raised.get(0).detail.contains("x=2 (+) at 0.375"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void attackThroughAPaneWindowAndACobwebWallFail() {
        row(-3, 4, 102 << 4);
        attack(TARGET);
        drain();
        world.clear();
        row(-3, 4, 30 << 4);
        attack(TARGET);
        drain();
        assertEquals(2, checks.failures(CheckType.WALL_D));
    }

    @Test
    void attackThroughAClosedDoorFails() {
        world.set(2, 64, 0, 64 << 4);
        world.set(2, 65, 0, 64 << 4 | 8);
        attack(TARGET);
        drain();
        assertEquals(1, checks.failures(CheckType.WALL_D));
    }

    @Test
    void openLineOfSightAndTallGrassPass() {
        attack(TARGET);
        drain();
        // One block of grass (0.8 high): the eye looks over it.
        for (int z = -3; z <= 4; z++) {
            world.set(2, 64, z, 31 << 4 | 1);
        }
        attack(TARGET);
        drain();
        assertEquals(2, checks.judged(CheckType.WALL_D));
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void aStoneWallIsWallAsAlone() {
        row(-3, 4, ShapedWorld.STONE);
        attack(TARGET);
        drain();
        assertEquals(1, checks.failures());
        assertEquals(0, checks.judged(CheckType.WALL_D));
        assertEquals(1, raised.size());
        assertEquals(CheckType.WALL_A, raised.get(0).check);
    }

    @Test
    void aimingThroughTheFencesAtAPeekingTargetFailsWallD() {
        // The fence row ends at z = 0 (its last post reaches z 0.625); the look crosses it at z 0.56.
        row(-3, 0, 85 << 4);
        lookAt(3.5, 0.6);
        attack(PEEKING_TARGET);
        drain();
        assertEquals(1, checks.failures(CheckType.WALL_D), raised.toString());
        assertTrue(raised.get(0).detail.contains("along the look"), raised.get(0).detail);
    }

    @Test
    void aimingPastTheFencesEndPasses() {
        row(-3, 0, 85 << 4);
        lookAt(3.5, 1.1);
        attack(PEEKING_TARGET);
        drain();
        assertEquals(1, checks.judged(CheckType.WALL_D));
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void blocksTheClientMayNotHaveHadDoNotCount() {
        row(-3, 4, 85 << 4);
        world.known = false;
        attack(TARGET);
        drain();
        assertTrue(raised.isEmpty());
    }

    @Test
    void aShapeGoneBeforeTheConfirmationPasses() {
        row(-3, 4, 85 << 4);
        attack(TARGET);
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(world, at, WallChecks.NEVER, ++mark, mark);
        world.set(2, 64, 0, 0);
        world.set(2, 65, 0, 0);
        checks.drain(world, at + 50 * MS, WallChecks.NEVER, ++mark, mark);
        assertEquals(1, checks.judged(CheckType.WALL_D));
        assertTrue(raised.isEmpty());
    }

    @Test
    void wallDOffJudgesNothing() {
        config = config.with(CheckType.WALL_D, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        row(-3, 4, 85 << 4);
        attack(TARGET);
        drain();
        assertEquals(0, checks.judged(CheckType.WALL_D));
        assertTrue(raised.isEmpty());
    }

    @Test
    void theHitGateIgnoresWallD() {
        row(-3, 4, 85 << 4);
        attack(TARGET);
        assertEquals(WallChecks.GATE_ALLOW, checks.refuseHit(TARGET, world, now, WallChecks.NEVER));
    }
}
