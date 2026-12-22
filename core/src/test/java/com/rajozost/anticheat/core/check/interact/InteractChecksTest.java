package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InteractA-D end to end. The player stands at (0.5, 64, 0.5) (eye 65.62); a chest-like block is at (4, 64, 0) and,
 * when {@link #wall} is set, a wall of full blocks fills the layer x = 2 (y 60-70, z -5..5).
 */
class InteractChecksTest {

    private static final long MS = 1_000_000L;
    private static final double EYE = (double) 1.62F;
    private static final int COVER = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final InteractChecks checks = new InteractChecks(CheckConfig::defaults, raised::add);
    private boolean wall = true;
    /** Instead of the wall: one full block at (2, 64, 0), over which the top of the block at x 4 stays visible. */
    private boolean lowWall;
    private final BlockView blocks = (x, y, z, acked) -> wall && x == 2 && y >= 60 && y <= 70 && z >= -5 && z <= 5
            || lowWall && x == 2 && y == 64 && z == 0;
    private long now;
    private long mark;
    private double px = 0.5;
    private double pz = 0.5;
    private float yaw = -90F;
    private float pitch;
    private short nextTransaction = -1;

    InteractChecksTest() {
        ctx.addPlaceListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        roundTrip();
        // Well past the join teleport's grace period.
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
        ctx.clientFlying(now += 50 * MS, true, px, 64, pz, true, yaw, pitch, true);
    }

    /** Looks at (x, y, z) and holds it for two ticks, so every rotation candidate is that one. */
    private void lookAt(double x, double y, double z) {
        double dx = x - px;
        double dy = y - (64 + EYE);
        double dz = z - pz;
        yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        tick();
        tick();
    }

    /** A click on the west face of block (x, y, z) at (x, hy, hz), then the tick's flying packet. */
    private void clickWest(int x, int y, int z, double hy, double hz) {
        ctx.clientBlockPlace(now += MS, 4);
        ctx.placeTarget(now, x, y, z, 0, (int) ((float) (hy - y) * 16.0F) & 0xFF,
                (int) ((float) (hz - z) * 16.0F) & 0xFF);
        tick();
    }

    private void dig(int x, int y, int z) {
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, x, y, z, 1, 0, 0);
        tick();
    }

    private void drain() {
        long at = now + InteractChecks.SETTLE_NANOS;
        checks.drain(blocks, at, InteractChecks.NEVER, ++mark, mark);
        checks.drain(blocks, at + 50 * MS, InteractChecks.NEVER, ++mark, mark);
    }

    // ---- InteractA ----

    @Test
    void digThroughALowWallWhileTheTopShowsFails() {
        // The block's top shows over the low wall, but the look goes to its middle, through the wall (GhostHand,
        // Nuker with rotations that ignore walls).
        wall = false;
        lowWall = true;
        lookAt(4.5, 64.5, 0.5);
        dig(4, 64, 0);
        dig(4, 64, 0);
        drain();
        assertEquals(2, checks.failures(CheckType.INTERACT_A), raised.toString());
        assertTrue(raised.get(0).detail.contains("2,64,0"), raised.get(0).detail);
    }

    @Test
    void digOverALowWallPasses() {
        wall = false;
        lowWall = true;
        lookAt(4.5, 65.0, 0.5);
        dig(4, 64, 0);
        lookAt(4.9, 64.9, 0.5);
        dig(4, 64, 0);
        drain();
        assertEquals(0, checks.failures(CheckType.INTERACT_A), raised.toString());
        assertEquals(2, checks.wallJudged());
    }

    @Test
    void clickThroughALowWallWhileTheTopShowsFails() {
        // A chest opened at the middle of its west face, the cursor's cube hidden behind the low wall.
        wall = false;
        lowWall = true;
        lookAt(4.0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        drain();
        assertEquals(2, checks.failures(CheckType.INTERACT_A), raised.toString());
    }

    @Test
    void clickOverALowWallPasses() {
        wall = false;
        lowWall = true;
        lookAt(4.0, 64.95, 0.5);
        clickWest(4, 64, 0, 64.95, 0.5);
        drain();
        assertEquals(0, checks.failures(CheckType.INTERACT_A), raised.toString());
    }

    @Test
    void chestOpenedThroughAWallFails() {
        lookAt(4.0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        drain();
        assertEquals(2, checks.wallJudged());
        assertEquals(2, checks.failures(CheckType.INTERACT_A));
        assertTrue(raised.get(1).confirmed);
        assertTrue(raised.get(0).detail.contains("x=2"), raised.get(0).detail);
    }

    @Test
    void chestWithAnOpenLineOfSightPasses() {
        wall = false;
        lookAt(4.0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        drain();
        assertEquals(1, checks.wallJudged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void theClickedBlockItselfIsNotAWall() {
        // The wall's own face at x = 2: the ray ends in that block.
        lookAt(2.0, 65.5, 0.5);
        clickWest(2, 65, 0, 65.5, 0.5);
        dig(2, 65, 0);
        drain();
        assertEquals(2, checks.wallJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_A));
    }

    @Test
    void blockDugThroughAWallFails() {
        lookAt(4.5, 64.5, 0.5);
        dig(4, 64, 0);
        drain();
        assertEquals(1, checks.failures(CheckType.INTERACT_A));
    }

    /**
     * A dig or click on a block far from the eye (block coordinates come from the packet, up to the world border) is
     * judged with bounded work: the wall search tries only the layers nearest the eye. Before, it walked every block
     * layer up to the target on the main thread (about 2.9E7 here; the drain never finished). WallChecks' own reach
     * gate does not cover this path.
     */
    @Test
    void farBlockCostsBoundedWork() {
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            lookAt(4.5, 64.5, 0.5);
            dig(29_000_000, 64, 0);
            clickWest(-29_000_000, 64, 0, 64.5, 0.5);
            drain();
        });
        assertEquals(2, checks.wallJudged());
        // The wall at x = 2 is still found in front of the eye for the dig to the east; nothing stops the click west.
        assertEquals(1, checks.failures(CheckType.INTERACT_A));
    }

    // ---- InteractB ----

    /** Spawns another player at (x, 64, z), certainly processed by the client. */
    private void spawnCover(double x, double z) {
        ctx.serverSpawnPlayer(now, COVER, (int) Math.round(x * 32), 64 * 32, (int) Math.round(z * 32));
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    @Test
    void chestOpenedThroughAPlayerFails() {
        wall = false;
        spawnCover(2.5, 0.5);
        lookAt(4.0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        clickWest(4, 64, 0, 64.5, 0.5);
        assertEquals(2, checks.failures(CheckType.INTERACT_B));
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void chestBesideAPlayerPasses() {
        wall = false;
        // Its box reaches z 0.85 at x 2.5; the line to z 0.95 passes it at z 0.76.
        spawnCover(2.5, 1.25);
        lookAt(4.0, 64.5, 0.95);
        clickWest(4, 64, 0, 64.5, 0.95);
        assertEquals(1, checks.playerJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
    }

    // ---- InteractC / InteractD ----

    /** A vanilla pick: the ray along (yaw, pitch) onto the floor (top of y 63), within 4.5. */
    private boolean digFloor(float yaw, float pitch) {
        Vec3 d = LookVector.vanilla(yaw, pitch, new Vec3());
        if (d.y >= 0) {
            return false;
        }
        double t = (64.0 - (64 + EYE)) / d.y;
        if (t > 4.5) {
            return false;
        }
        dig((int) Math.floor(px + d.x * t), 63, (int) Math.floor(pz + d.z * t));
        return true;
    }

    @Test
    void vanillaDigsPass() {
        Random random = new Random(5);
        int digs = 0;
        for (int i = 0; i < 2000; i++) {
            yaw = random.nextFloat() * 360.0F - 180.0F;
            pitch = random.nextFloat() * 180.0F - 90.0F;
            px = random.nextDouble() * 2;
            pz = random.nextDouble() * 2;
            tick();
            if (digFloor(yaw, pitch)) {
                digs++;
            }
        }
        assertTrue(digs > 500, "digs " + digs);
        assertEquals(digs, checks.digsJudged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void nukerDiggingBehindFailsD() {
        lookAt(10.5, 65.5, 0.5);
        for (int i = 0; i < 3; i++) {
            // Behind the player, within reach.
            dig(-2, 64, 0);
        }
        assertEquals(3, checks.failures(CheckType.INTERACT_D));
        assertEquals(0, checks.failures(CheckType.INTERACT_C));
        assertTrue(checks.violations(CheckType.INTERACT_D) > 0);
    }

    @Test
    void digBeyondReachFailsC() {
        lookAt(7.5, 64.5, 0.5);
        dig(7, 64, 0);
        dig(7, 64, 0);
        assertEquals(2, checks.failures(CheckType.INTERACT_C));
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
    }

    @Test
    void digAtTheEdgeOfReachPasses() {
        // Eye to the block's nearest corner: about 4.32.
        lookAt(4.2, 66.2, 3.2);
        dig(4, 66, 3);
        assertEquals(0, checks.failures(CheckType.INTERACT_C));
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
    }

    @Test
    void digPastSurvivalReachFailsCInSurvival() {
        // Eye to the block's nearest point: about 4.54 (over 4.5, under creative 5.0).
        lookAt(5.5, 64.5, 0.5);
        dig(5, 64, 0);
        assertEquals(1, checks.failures(CheckType.INTERACT_C));
    }

    @Test
    void creativeFromLoginWithoutJoinPacketPassesC() {
        // No JOIN_GAME game mode was seen (the session registered after it): the platform supplies it at login.
        assertFalse(ctx.gameMode().known());
        ctx.serverGameMode(now, GameModeTracker.CREATIVE);
        roundTrip();
        roundTrip();
        assertEquals(GameModeTracker.CREATIVE, ctx.gameMode().applied());
        lookAt(5.5, 64.5, 0.5);
        dig(5, 64, 0);
        assertEquals(0, checks.failures(CheckType.INTERACT_C));
    }

    @Test
    void abortAndDropAreNotJudged() {
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_ABORT);
        ctx.clientDigging(now, ConnectionEvents.DIG_DROP_ITEM);
        tick();
        assertEquals(0, checks.digsJudged());
    }
}
