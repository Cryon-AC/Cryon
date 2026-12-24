package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WallA end to end: the player at (0.5, 64, 0.5) attacks a target at (3.5, 64, 0.5); a wall of full blocks is the
 * layer x = {@link #wallX} when {@link #wall} is set, and counts only for attacks after the client answered transaction
 * {@link #wallSentAfter} and until {@link #wallChanged} (a change the view learned of).
 */
class WallChecksTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int FAR_TARGET = 8;
    /** At (3.5, 64, 1.2): its box reaches past the wall's edge at z = 1 when {@link #wallMaxZ} is 0. */
    private static final int PEEKING_TARGET = 9;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig config = CheckConfig.defaults();
    private final CameraWatch camera = new CameraWatch();
    private final WallChecks checks = new WallChecks(() -> config, raised::add, camera);
    private boolean wall = true;
    private int wallX = 2;
    private int wallMaxZ = 5;
    private float yaw = -90F;
    private long wallSentAfter;
    private boolean wallChanged;
    private final BlockView blocks = (x, y, z, acked) -> wall && !wallChanged && acked > wallSentAfter
            && x == wallX && y >= 60 && y <= 70 && z >= -5 && z <= wallMaxZ;
    private long now;
    private long mark;
    private short nextTransaction = -3;

    WallChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(now += MS, 0, (short) -1, false);
        ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
        // 5.6 blocks away: within creative reach, beyond the creative block trace.
        ctx.serverSpawnPlayer(now, FAR_TARGET, 196, 64 * 32, 16);
        ctx.serverSpawnPlayer(now, PEEKING_TARGET, 112, 64 * 32, 38);
        ctx.serverTransaction(now, 0, (short) -2, false);
        ctx.clientTransaction(now += MS, 0, (short) -1, true);
        ctx.clientTransaction(now, 0, (short) -2, true);
        // Well past the join teleport's grace period.
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    /** Turns to look at (x, z) at eye height and holds it for two ticks, so every rotation candidate is that one. */
    private void lookAt(double x, double z) {
        yaw = (float) -Math.toDegrees(Math.atan2(x - 0.5, z - 0.5));
        tick();
        tick();
    }

    private void attack() {
        attack(TARGET);
    }

    private void attack(int target) {
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, target);
        tick();
    }

    /** Two drains a tick apart, every mark run at once: the first finds walls, the second confirms them. */
    private void drain(long at) {
        drain(at, WallChecks.NEVER);
    }

    private void drain(long at, long newWorldNanos) {
        checks.drain(blocks, at, newWorldNanos, ++mark, mark);
        checks.drain(blocks, at + 50 * MS, newWorldNanos, ++mark, mark);
    }

    private void creative() {
        short id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        ctx.serverGameMode(now, ConnectionEvents.GAME_MODE_CREATIVE);
        ctx.serverTransaction(now, 0, nextTransaction--, false);
        ctx.clientTransaction(now += MS, 0, id, true);
        ctx.clientTransaction(now, 0, (short) (id - 1), true);
    }

    @Test
    void attackThroughAWallFails() {
        attack();
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(2, checks.judged(CheckType.WALL_A));
        assertEquals(2, checks.failures());
        assertTrue(raised.get(0).detail.contains("x=2 (+)"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    /**
     * An attack from a position far beyond any reach is not judged (ReachA's), and costs no more than a near one: the
     * proofs walk the block layers between eye and target, which a far claimed position made unbounded on the main
     * thread (found by the packet fuzzer, docs/FUZZ.md).
     */
    @Test
    void attacksFromBeyondReachAreNotJudgedAndCostBoundedWork() {
        for (double far : new double[]{-2.9E7, 2.9E7, 1.0E300}) {
            ctx.clientFlying(now += 50 * MS, true, far, 64, 0.5, true, yaw, 0F, true);
            ctx.clientSwing(now += MS);
            ctx.clientAttack(now += MS, TARGET);
            ctx.clientFlying(now += 50 * MS, true, far, 64, 0.5, true, yaw, 0F, true);
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                    () -> drain(now + WallChecks.SETTLE_NANOS));
        }
        assertEquals(0, checks.judged(CheckType.WALL_A));
        assertTrue(raised.isEmpty());
        // Back in reach, the wall is judged as before.
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.failures());
    }

    @Test
    void withinReachIsFalseForFarOrNonFiniteCandidates() {
        double[] eye = {0.0, 65.0, 0.0, 0.1, 65.2, 0.1};
        assertTrue(WallChecks.withinReach(eye, new double[][]{{3.0, 64.0, -0.3, 3.6, 65.8, 0.3}}));
        assertFalse(WallChecks.withinReach(eye, new double[][]{{3.0, 64.0, -0.3, 3.6, 65.8, 0.3},
                {30.0, 64.0, -0.3, 30.6, 65.8, 0.3}}));
        assertFalse(WallChecks.withinReach(eye, new double[][]{{Double.NaN, 64.0, -0.3, 3.6, 65.8, 0.3}}));
        assertFalse(WallChecks.withinReach(new double[]{1E300, 65, 0, 1E300, 65.2, 0.1},
                new double[][]{{3.0, 64.0, -0.3, 3.6, 65.8, 0.3}}));
    }

    @Test
    void openLineOfSightPasses() {
        wall = false;
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertTrue(raised.isEmpty());
    }

    @Test
    void attacksWaitUntilTheySettled() {
        attack();
        long arrival = now - 50 * MS;
        for (int i = 0; i < 3; i++) {
            checks.drain(blocks, arrival + WallChecks.SETTLE_NANOS - 1, WallChecks.NEVER, ++mark, mark);
        }
        assertEquals(0, checks.judged(CheckType.WALL_A));
        drain(arrival + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
    }

    @Test
    void aWallIsConfirmedOnlyAfterTheNextDrainsMarkHasRun() {
        attack();
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(blocks, at, WallChecks.NEVER, 1, 1);
        // The mark queued on this drain has not run on the network thread yet.
        checks.drain(blocks, at + 50 * MS, WallChecks.NEVER, 2, 1);
        assertTrue(checks.hasQueued());
        assertEquals(0, checks.judged(CheckType.WALL_A));
        checks.drain(blocks, at + 100 * MS, WallChecks.NEVER, 3, 2);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(1, checks.failures());
        assertFalse(checks.hasQueued());
    }

    @Test
    void aWallTheClientLearnedOfOnlyAfterTheFirstLookPasses() {
        // A plugin set the wall without an event; its block packet was recorded after the first drain had seen it.
        attack();
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(blocks, at, WallChecks.NEVER, 1, 1);
        wallChanged = true;
        checks.drain(blocks, at + 50 * MS, WallChecks.NEVER, 2, 2);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(0, checks.failures());
    }

    @Test
    void onlyTheWallFoundFirstCanConfirm() {
        attack();
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(blocks, at, WallChecks.NEVER, 1, 1);
        // The first wall is gone and another one stands now; its packets may not be recorded yet.
        wallX = 3;
        checks.drain(blocks, at + 50 * MS, WallChecks.NEVER, 2, 2);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(0, checks.failures());
    }

    @Test
    void attacksNearANewWorldAreDropped() {
        attack();
        drain(now + WallChecks.SETTLE_NANOS, now - WallChecks.GRACE_NANOS / 2);
        attack();
        drain(now + WallChecks.SETTLE_NANOS, now + 10 * MS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
        assertTrue(raised.isEmpty());
    }

    @Test
    void aNewWorldBeforeTheConfirmationDropsTheProof() {
        attack();
        long at = now + WallChecks.SETTLE_NANOS;
        checks.drain(blocks, at, WallChecks.NEVER, 1, 1);
        checks.drain(blocks, at + 50 * MS, at, 2, 2);
        assertEquals(0, checks.judged(CheckType.WALL_A));
        assertFalse(checks.hasQueued());
    }

    @Test
    void attacksRightAfterAnAnsweredTeleportAreJudged() {
        // A pearl or a setback within the world: no grace once the client answered it (before, 3 s without WallA).
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0x18);
        short id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        // Not answered yet, so not handled yet (the C06 would come first): judged from where the client reported itself.
        assertEquals(1, checks.judged(CheckType.WALL_A));
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.clientTransaction(now += MS, 0, id, true);
        attack();
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(3, checks.judged(CheckType.WALL_A));
        assertEquals(3, checks.failures());
        assertEquals(WallChecks.GATE_WALL, gate(TARGET));
    }

    @Test
    void creativeAttacksWithinTheCreativeBlockTraceFail() {
        creative();
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(1, checks.failures());
    }

    @Test
    void creativeAttacksBeyondTheCreativeBlockTracePass() {
        creative();
        attack(FAR_TARGET);
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertTrue(raised.isEmpty());
    }

    @Test
    void survivalAttacksOnAFarTargetFail() {
        // Not a vanilla hit at all (beyond 3 blocks), and the 4.5 block trace would have hit the wall.
        attack(FAR_TARGET);
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.failures());
    }

    @Test
    void blocksTheClientMayNotHaveHadDoNotCount() {
        // The wall was sent after the client's last answered transaction: it may not have been on its screen yet.
        wallSentAfter = ctx.latency().ackedSequence();
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(0, checks.failures());
        short id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        ctx.clientTransaction(now += MS, 0, id, true);
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.failures());
    }

    @Test
    void disabledCheckIsNotJudged() {
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
    }

    @Test
    void attacksWhileTheCameraMayBeOnAnotherEntityAreNotJudged() {
        // A plugin moved the client's camera onto another entity: it clicks from that entity's eyes and sends no
        // flying packet until the camera is back, so the attack is resolved at the first flying packet after it.
        short id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        camera.cameraAway(ctx.latency().sentSequence());
        short after = nextTransaction--;
        ctx.serverTransaction(now, 0, after, false);
        ctx.clientTransaction(now += MS, 0, id, true);
        ctx.clientTransaction(now, 0, after, true);
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.failures(), "judged again from the next span on");
    }

    @Test
    void attacksOfASpanThatLeftSpectatorModeAreNotJudged() {
        short id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        ctx.serverGameMode(now, ConnectionEvents.GAME_MODE_SPECTATOR);
        ctx.clientTransaction(now += MS, 0, id, true);
        tick();
        id = nextTransaction--;
        ctx.serverTransaction(now, 0, id, false);
        ctx.serverGameMode(now, ConnectionEvents.GAME_MODE_SURVIVAL);
        short after = nextTransaction--;
        ctx.serverTransaction(now, 0, after, false);
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, TARGET);
        ctx.clientTransaction(now += MS, 0, id, true);
        ctx.clientTransaction(now, 0, after, true);
        tick();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
    }

    @Test
    void clearDropsQueuedAttacks() {
        attack();
        checks.clear();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
        attack();
        checks.drain(blocks, now + WallChecks.SETTLE_NANOS, WallChecks.NEVER, ++mark, mark);
        assertTrue(checks.hasQueued());
        checks.clear();
        assertFalse(checks.hasQueued());
    }

    @Test
    void aimingThroughTheWallAtAPeekingTargetFailsWallC() {
        // Part of the target shows past the wall's edge (WallA passes), but the look goes through the wall.
        wallMaxZ = 0;
        lookAt(3.5, 1.2);
        attack(PEEKING_TARGET);
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_A));
        assertEquals(0, checks.failures());
        assertEquals(1, checks.judged(CheckType.WALL_C));
        assertEquals(1, checks.failures(CheckType.WALL_C));
        assertEquals(CheckType.WALL_C, raised.get(0).check);
        assertTrue(raised.get(0).detail.contains("x=2 (+)"), raised.get(0).detail);
    }

    @Test
    void aimingPastTheWallsEdgePasses() {
        wallMaxZ = 0;
        lookAt(3.5, 1.6);
        attack(PEEKING_TARGET);
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.judged(CheckType.WALL_C));
        assertTrue(raised.isEmpty());
    }

    @Test
    void wallAFailureIsNotCountedAgainByWallC() {
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(1, checks.failures());
        assertEquals(0, checks.judged(CheckType.WALL_C));
        assertEquals(1, raised.size());
    }

    @Test
    void wallCAloneJudgesWhenWallAIsOff() {
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        attack();
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_A));
        assertEquals(1, checks.failures(CheckType.WALL_C));
    }

    @Test
    void aLookThatMissesTheTargetIsNotJudgedByWallC() {
        wallMaxZ = 0;
        lookAt(3.5, -3.0);
        attack(PEEKING_TARGET);
        drain(now + WallChecks.SETTLE_NANOS);
        assertEquals(0, checks.judged(CheckType.WALL_C));
        assertTrue(raised.isEmpty());
    }

    // ---- hit gate (server-side hit validation) ----------------------------------------------------------------------

    private int gate(int target) {
        return checks.refuseHit(target, blocks, now, WallChecks.NEVER);
    }

    @Test
    void gateRefusesAHitThroughAWall() {
        attack();
        assertEquals(WallChecks.GATE_WALL, gate(TARGET));
    }

    @Test
    void gateLetsAHitWithAnOpenLineOfSightLand() {
        wall = false;
        attack();
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
    }

    @Test
    void gateRefusesAHitAimedThroughTheWallAtAPeekingTarget() {
        wallMaxZ = 0;
        lookAt(3.5, 1.2);
        attack(PEEKING_TARGET);
        assertEquals(WallChecks.GATE_AIM, gate(PEEKING_TARGET));
    }

    @Test
    void gateLetsAHitAimedPastTheWallsEdgeLand() {
        wallMaxZ = 0;
        lookAt(3.5, 1.6);
        attack(PEEKING_TARGET);
        assertEquals(WallChecks.GATE_ALLOW, gate(PEEKING_TARGET));
    }

    @Test
    void gateLetsTheHitLandIfAnyRecentAttackOnTheTargetConnects() {
        // The server cannot tell which of the two it is applying: one of them was a legit hit past the edge.
        wallMaxZ = 0;
        lookAt(3.5, 1.6);
        attack(PEEKING_TARGET);
        lookAt(3.5, 1.2);
        attack(PEEKING_TARGET);
        assertEquals(WallChecks.GATE_ALLOW, gate(PEEKING_TARGET));
    }

    @Test
    void gateIgnoresAttacksOnOtherTargets() {
        attack(PEEKING_TARGET);
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
    }

    @Test
    void gateForgetsAttacksOlderThanItsWindow() {
        attack();
        assertEquals(WallChecks.GATE_ALLOW,
                checks.refuseHit(TARGET, blocks, now + WallChecks.GATE_WINDOW_NANOS, WallChecks.NEVER));
    }

    @Test
    void gateLetsHitsNearANewWorldLand() {
        attack();
        assertEquals(WallChecks.GATE_ALLOW, checks.refuseHit(TARGET, blocks, now, now - WallChecks.GRACE_NANOS / 2));
    }

    /** {@code count} attacks on {@code target} in one client tick (16 at most: the most one tick keeps). */
    private void burst(int target, int count) {
        for (int i = 0; i < count; i++) {
            ctx.clientSwing(now += MS);
            ctx.clientAttack(now, target);
        }
        tick();
    }

    @Test
    void gateOpensWhenTheRingOverwroteARecentAttack() {
        // An attack that could not be judged, then one proven hidden, both on the target; the ring then overwrites the
        // first. The server may be applying that one now: the hit lands (before, the proven one alone refused it).
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D))
                .with(CheckType.WALL_C, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        attack();
        config = CheckConfig.defaults();
        attack();
        int others = WallChecks.GATE_SIZE - 1;
        for (; others >= 16; others -= 16) {
            burst(PEEKING_TARGET, 16);
        }
        burst(PEEKING_TARGET, others);
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
        while (now < WallChecks.GRACE_NANOS * 2) {
            tick();
        }
        attack();
        assertEquals(WallChecks.GATE_WALL, gate(TARGET));
    }

    @Test
    void gateStaysShutWhenTheRingOnlyOverwroteOldAttacks() {
        for (int i = 0; i < WallChecks.GATE_SIZE + 8; i++) {
            attack(PEEKING_TARGET);
        }
        attack();
        assertEquals(WallChecks.GATE_WALL, gate(TARGET));
    }

    @Test
    void gateLetsTheHitLandIfARecentAttackCouldNotBeJudged() {
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D))
                .with(CheckType.WALL_C, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D))
                .with(CheckType.WALL_D, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        attack();
        config = CheckConfig.defaults();
        attack();
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
    }

    @Test
    void gateIsOffWithWallAAndWallCDisabled() {
        attack();
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D))
                .with(CheckType.WALL_C, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
    }

    @Test
    void gateUsesWallCAloneWhenWallAIsOff() {
        config = config.with(CheckType.WALL_A, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        attack();
        assertEquals(WallChecks.GATE_AIM, gate(TARGET));
    }

    @Test
    void gateRefusesNothingForABlockTheClientMayNotHaveHad() {
        wallSentAfter = Long.MAX_VALUE;
        attack();
        assertEquals(WallChecks.GATE_ALLOW, gate(TARGET));
    }
}
