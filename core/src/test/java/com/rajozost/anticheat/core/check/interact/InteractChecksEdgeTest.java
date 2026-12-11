package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** InteractA-D: what is skipped (bad input, disabled checks, teleports, spectators) and the queue bookkeeping. */
class InteractChecksEdgeTest {

    private static final long MS = 1_000_000L;
    private static final double EYE = (double) 1.62F;
    private static final CheckSettings OFF = new CheckSettings(false, false, 2.5D, 0.05D, 0.0D);

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig cfg = CheckConfig.defaults();
    private final InteractChecks checks = new InteractChecks(() -> cfg, raised::add);
    /** A wall of full blocks in the layer x = 2. */
    private final BlockView blocks = (x, y, z, acked) -> x == 2 && y >= 60 && y <= 70 && z >= -5 && z <= 5;
    private long now;
    private long mark;
    private float yaw = -90F;
    private float pitch;
    private short nextTransaction = -1;

    InteractChecksEdgeTest() {
        ctx.addPlaceListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        roundTrip();
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void roundTrip() {
        short id = nextTransaction--;
        ctx.serverTransaction(now += MS, 0, id, false);
        ctx.clientTransaction(now += MS, 0, id, true);
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    private void lookAt(double x, double y, double z) {
        double dx = x - 0.5;
        double dy = y - (64 + EYE);
        double dz = z - 0.5;
        yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        tick();
        tick();
    }

    private void clickChest(int face) {
        ctx.clientBlockPlace(now += MS, face);
        ctx.placeTarget(now, 4, 64, 0, 0, 8, 8);
        tick();
    }

    private void dig(int x, int y, int z) {
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, x, y, z, 1, 0, 0);
        tick();
    }

    private void drain(long teleport) {
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at, teleport, ++mark, mark);
        checks.drain(blocks, at + 50 * MS, teleport, ++mark, mark);
    }

    @Test
    void faceOutsideTheSixSidesIsNotCaptured() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(255);
        clickChest(-1);
        assertFalse(checks.hasQueued());
        drain(InteractChecks.NEVER);
        assertEquals(0, checks.wallJudged());
    }

    @Test
    void targetsWithoutTheirPacketAreIgnored() {
        lookAt(4.0, 64.5, 0.5);
        ctx.placeTarget(now, 4, 64, 0, 0, 8, 8);
        ctx.digTarget(now, 4, 64, 0, 1, 0, 0);
        tick();
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.digsJudged());
    }

    @Test
    void spectatorIsNotJudged() {
        ctx.serverGameMode(now, GameModeTracker.SPECTATOR);
        roundTrip();
        roundTrip();
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        dig(7, 64, 0);
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.digsJudged());
    }

    @Test
    void pendingIsBoundedPerTick() {
        lookAt(4.0, 64.5, 0.5);
        for (int i = 0; i < InteractChecks.MAX_PENDING + 4; i++) {
            ctx.clientBlockPlace(now += MS, 4);
            ctx.placeTarget(now, 4, 64, 0, 0, 8, 8);
        }
        tick();
        drain(InteractChecks.NEVER);
        assertEquals(InteractChecks.MAX_PENDING, checks.wallJudged());
        assertEquals(InteractChecks.MAX_PENDING, checks.failures(CheckType.INTERACT_A));
    }

    @Test
    void teleportNearTheClickDropsIt() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        assertTrue(checks.hasQueued());
        drain(now);
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.wallJudged());
    }

    @Test
    void teleportBetweenProofAndConfirmDropsIt() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at, InteractChecks.NEVER, ++mark, 0);
        assertTrue(checks.hasQueued(), "proven, waiting for its mark");
        checks.drain(blocks, at, now, ++mark, mark);
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.failures(CheckType.INTERACT_A));
    }

    @Test
    void proofThatNeverConfirmsExpires() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at, InteractChecks.NEVER, ++mark, 0);
        checks.drain(blocks, at + InteractChecks.GRACE_NANOS, InteractChecks.NEVER, ++mark, 0);
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.failures(CheckType.INTERACT_A));
    }

    @Test
    void wallRemovedBeforeConfirmPasses() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at, InteractChecks.NEVER, ++mark, 0);
        checks.drain((x, y, z, acked) -> false, at, InteractChecks.NEVER, ++mark, mark);
        assertEquals(1, checks.wallJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_A));
    }

    @Test
    void clearDropsEverything() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        clickChest(4);
        checks.drain(blocks, now + InteractChecks.SETTLE_NANOS - 100 * MS, InteractChecks.NEVER, ++mark, 0);
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at - 50 * MS, InteractChecks.NEVER, ++mark, 0);
        assertTrue(checks.hasQueued());
        checks.clear();
        assertFalse(checks.hasQueued());
        drain(InteractChecks.NEVER);
        assertEquals(0, checks.wallJudged());
    }

    @Test
    void disabledChecksJudgeNothing() {
        for (CheckType t : new CheckType[]{CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C,
                CheckType.INTERACT_D}) {
            cfg = cfg.with(t, OFF);
        }
        lookAt(10.5, 65.5, 0.5);
        clickChest(4);
        dig(-2, 64, 0);
        dig(7, 64, 0);
        assertFalse(checks.hasQueued());
        drain(InteractChecks.NEVER);
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(0, checks.playerJudged());
        assertEquals(0, checks.wallJudged());
    }

    @Test
    void disablingAAfterCaptureDropsTheQueue() {
        lookAt(4.0, 64.5, 0.5);
        clickChest(4);
        cfg = cfg.with(CheckType.INTERACT_A, OFF);
        drain(InteractChecks.NEVER);
        assertFalse(checks.hasQueued());
        assertEquals(0, checks.wallJudged());
    }

    @Test
    void sneakToggleJudgesBothEyeHeights() {
        lookAt(4.5, 64.5, 0.5);
        ctx.clientEntityAction(now += MS, ConnectionEvents.ACTION_START_SNEAKING);
        tick();
        dig(4, 64, 0);
        tick();
        dig(4, 64, 0);
        ctx.clientEntityAction(now += MS, ConnectionEvents.ACTION_STOP_SNEAKING);
        tick();
        dig(4, 64, 0);
        assertEquals(3, checks.digsJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_C));
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
    }

    @Test
    void resultsPerCheck() {
        assertTrue(InteractChecks.judges(CheckType.INTERACT_C));
        assertFalse(InteractChecks.judges(CheckType.REACH_A));
        assertThrows(IllegalArgumentException.class, () -> checks.buffer(CheckType.REACH_A));
        lookAt(10.5, 65.5, 0.5);
        dig(-2, 64, 0);
        assertTrue(checks.buffer(CheckType.INTERACT_D) > 0.0D);
        assertEquals(0.0D, checks.buffer(CheckType.INTERACT_B));
        assertEquals(0, checks.violations(CheckType.INTERACT_A));
    }
}
