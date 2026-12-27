package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The glitch guard: a client walks or is knocked into or through a block it may hold open (its own click on a door,
 * its own dig) that the server holds closed (WorldGuard refused it). Nothing is reported; once the server still holds
 * the block {@link PhaseChecks#GLITCH_CONFIRM_NANOS} later, the platform sets back. A block the server let go is
 * dropped, and a player who stays on its own side is never set back.
 */
class GlitchGuardTest {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 7;
    /** An oak door, closed, facing east: its box is the west 0.1875 of the cell. */
    private static final int DOOR_CLOSED = 64 << 4;
    private static final int DOOR_OPEN = 64 << 4 | 4;
    private static final int DOOR_TOP = 64 << 4 | 8;

    static final class World implements PredictionWorld {
        final Map<Long, Integer> client = new HashMap<>();
        final Map<Long, Integer> server = new HashMap<>();
        boolean inFlight;

        static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }

        void both(int x, int y, int z, int s) {
            client.put(key(x, y, z), s);
            server.put(key(x, y, z), s);
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int state(int x, int y, int z) {
            return client.getOrDefault(key(x, y, z), 0);
        }

        @Override
        public boolean columnInFlight(int x, int z) {
            return inFlight;
        }

        @Override
        public int serverState(int x, int y, int z) {
            return server.getOrDefault(key(x, y, z), 0);
        }
    }

    static final class Sim {
        final World world = new World();
        final List<Violation> flags = new ArrayList<>();
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        final PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        long now = TICK;

        Sim() {
            ctx.addTickListener(checks);
            ctx.addTickListener((p, n) -> checks.drain((x, y, z, a) -> false, world, false, true));
            ctx.serverJoinGame(0L, SELF);
            for (int x = -4; x <= 8; x++) {
                for (int z = -4; z <= 4; z++) {
                    world.both(x, 63, z, 1 << 4);
                }
            }
        }

        void at(double x, double z) {
            now += TICK;
            ctx.clientFlying(now, true, x, 64.0D, z, true, 0.0F, 0.0F, true);
        }

        /** A door at x 2 across z -1..1: closed on the server, either way on the client (its own click in flight). */
        void door(int serverLower) {
            for (int z = -1; z <= 1; z++) {
                world.client.put(World.key(2, 64, z), BlockStates.either(DOOR_CLOSED, DOOR_OPEN));
                world.server.put(World.key(2, 64, z), serverLower);
                world.both(2, 65, z, DOOR_TOP);
            }
        }
    }

    @Test
    void knockedThroughARefusedDoorIsSetBack() {
        Sim sim = new Sim();
        sim.door(DOOR_CLOSED);
        sim.at(1.69D, 0.5D);
        sim.at(1.69D, 0.5D);
        // A knockback through the door (0.19 thick) in one tick.
        sim.at(2.6D, 0.5D);
        assertTrue(sim.checks.glitchPending());
        assertTrue(sim.checks.takeGlitchSeen());
        assertFalse(sim.checks.glitchConfirmed(sim.world, sim.now + PhaseChecks.GLITCH_CONFIRM_NANOS / 2));
        assertTrue(sim.checks.glitchConfirmed(sim.world, sim.now + PhaseChecks.GLITCH_CONFIRM_NANOS));
        assertEquals(1, sim.checks.glitchSetbacks());
        assertTrue(sim.flags.isEmpty(), "a glitch is not reported: " + sim.flags);
    }

    @Test
    void pushedIntoARefusedDoorIsSetBack() {
        Sim sim = new Sim();
        sim.door(DOOR_CLOSED);
        sim.at(1.69D, 0.5D);
        sim.at(1.69D, 0.5D);
        sim.at(1.85D, 0.5D);
        assertTrue(sim.checks.glitchPending());
        assertTrue(sim.checks.glitchConfirmed(sim.world, sim.now + PhaseChecks.GLITCH_CONFIRM_NANOS));
        assertTrue(sim.flags.isEmpty(), "a glitch is not reported: " + sim.flags);
    }

    @Test
    void aMinedBlockTheServerRestoredIsSetBack() {
        Sim sim = new Sim();
        // The client broke a block in the wall (its own dig); the server refused it.
        for (int z = -1; z <= 1; z++) {
            sim.world.both(2, 65, z, 1 << 4);
            sim.world.server.put(World.key(2, 64, z), 1 << 4);
            sim.world.client.put(World.key(2, 64, z), 1 << 4 | BlockStates.OR_AIR);
        }
        sim.world.client.put(World.key(2, 65, 0), 1 << 4 | BlockStates.OR_AIR);
        sim.world.server.put(World.key(2, 65, 0), 1 << 4);
        sim.at(1.69D, 0.5D);
        sim.at(1.69D, 0.5D);
        sim.at(1.95D, 0.5D);
        assertTrue(sim.checks.glitchPending());
        assertTrue(sim.checks.glitchConfirmed(sim.world, sim.now + PhaseChecks.GLITCH_CONFIRM_NANOS));
        assertTrue(sim.flags.isEmpty(), "a glitch is not reported: " + sim.flags);
    }

    /** Just logged in, with a slow line: the ground is on its way, and without it the client sinks 0.1 a tick. */
    @Test
    void sinkingInAChunkOnItsWayIsNotSetBack() {
        for (boolean inFlight : new boolean[] {true, false}) {
            Sim sim = new Sim();
            sim.world.inFlight = inFlight;
            for (int x = -4; x <= 8; x++) {
                for (int z = -4; z <= 4; z++) {
                    sim.world.client.put(World.key(x, 63, z), 1 << 4 | BlockStates.OR_AIR);
                }
            }
            sim.at(0.5D, 0.5D);
            sim.at(0.5D, 0.5D);
            sim.now += TICK;
            sim.ctx.clientFlying(sim.now, true, 0.5D, 63.902D, 0.5D, true, 0.0F, 0.0F, false);
            // In a chunk the client has, only a block of its own makes the ground open: that is a glitch.
            assertEquals(!inFlight, sim.checks.glitchPending());
        }
    }

    @Test
    void aDoorTheServerOpenedIsNotSetBack() {
        Sim sim = new Sim();
        // The server closed it when the move arrived but opened it before the decision (its own answer to the click).
        sim.door(DOOR_CLOSED);
        sim.at(1.69D, 0.5D);
        sim.at(1.69D, 0.5D);
        sim.at(2.6D, 0.5D);
        assertTrue(sim.checks.glitchPending());
        for (int z = -1; z <= 1; z++) {
            sim.world.server.put(World.key(2, 64, z), DOOR_OPEN);
        }
        assertFalse(sim.checks.glitchConfirmed(sim.world, sim.now + PhaseChecks.GLITCH_CONFIRM_NANOS));
        assertFalse(sim.checks.glitchPending());
        assertEquals(0, sim.checks.glitchSetbacks());
    }

    @Test
    void anOpenDoorAndTheNearSideAreNotGlitches() {
        Sim sim = new Sim();
        sim.door(DOOR_OPEN);
        sim.at(1.69D, 0.5D);
        sim.at(1.69D, 0.5D);
        sim.at(2.6D, 0.5D);
        assertFalse(sim.checks.glitchPending());
        Sim near = new Sim();
        near.door(DOOR_CLOSED);
        near.at(1.0D, 0.5D);
        near.at(1.3D, 0.5D);
        near.at(1.69D, 0.5D);
        assertFalse(near.checks.glitchPending());
        assertTrue(sim.flags.isEmpty() && near.flags.isEmpty());
    }

    /** A block put beside a fence gives it an arm: a client already in the arm walks on through it. */
    @Test
    void aFenceMayHaveAnArmTowardsABlockThatIsOnItsWay() {
        for (boolean onItsWay : new boolean[]{true, false}) {
            Sim sim = new Sim();
            sim.world.both(2, 64, 0, 85 << 4);
            if (onItsWay) {
                sim.world.client.put(World.key(1, 64, 0), BlockStates.either(1 << 4, 0));
                sim.world.server.put(World.key(1, 64, 0), 1 << 4);
            }
            sim.at(2.07D, 0.5D);
            sim.at(2.07D, 0.5D);
            sim.at(2.19D, 0.5D);
            sim.at(2.31D, 0.5D);
            assertEquals(onItsWay, sim.flags.isEmpty(), "on its way " + onItsWay + ": " + sim.flags);
        }
    }
}
