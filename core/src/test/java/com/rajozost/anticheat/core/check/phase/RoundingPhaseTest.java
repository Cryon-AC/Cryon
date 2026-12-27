package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/** Up to 1.12.2 a client a rounding error inside a block walks into it: only where a client's own box can be there. */
class RoundingPhaseTest {

    private static final double W = (double) 0.3F;
    private static final int STONE = 1;
    private static final int CHEST = 54;
    private static final int[] RELEASES = {5, 47, 107, 340, 404, 477, 774};

    /** Air over a floor at y 0, and a row of one block, two high, at z = {@code row}. */
    private static final class World implements PredictionWorld, BlockView {
        final int row;
        final int block;

        World(int row, int block) {
            this.row = row;
            this.block = block;
        }

        @Override
        public boolean legacy() {
            return false;
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 1 ? STONE << 4 : z == row && y <= 2 ? block << 4 | 2 : 0;
        }

        @Override
        public boolean solid(int x, int y, int z, long acked) {
            return state(x, y, z) >>> 4 == STONE;
        }

        @Override
        public void at(long acked) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    /** Stands at {@code z}, put there by the server or by its own moves, and walks 0.5 towards the lower z. */
    private static Map<String, Integer> walkIn(int protocol, World world, double z, boolean teleported) {
        Map<String, Integer> flags = new TreeMap<>();
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(phase);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        player.clientFlying(nanos, true, 0.5D, 1.0D, z + 0.2D, true, 0.0F, 0.0F, true);
        phase.drain(world, world, false);
        nanos += 50_000_000L;
        if (teleported) {
            player.serverPlayerPosLook(nanos, 0.5D, 1.0D, z, 0.0F, 0.0F, 0);
        }
        player.clientFlying(nanos, true, 0.5D, 1.0D, z, true, 0.0F, 0.0F, !teleported);
        phase.drain(world, world, false);
        for (int i = 1; i <= 5; i++) {
            nanos += 50_000_000L;
            player.clientFlying(nanos, true, 0.5D, 1.0D, z - 0.1D * i, false, 0.0F, 0.0F, true);
            phase.drain(world, world, false);
        }
        return flags;
    }

    private static void check(boolean own, int protocol, World world, double z, boolean teleported) {
        Map<String, Integer> flags = walkIn(protocol, world, z, teleported);
        assertEquals(own, flags.isEmpty(), protocol + " from " + z + ", teleported " + teleported + ": " + flags);
    }

    /** A setback may be a few ulps in. Farther in the client chose the place itself, also at x.3 (1.2E-8 in). */
    @Test
    void teleportedAHairIntoAWall() {
        for (int protocol : RELEASES) {
            for (int block : new int[] {STONE, CHEST}) {
                double face = block == STONE ? 0.0D : -0.0625D;
                for (int far = 0; far <= 40; far += 20) {
                    World world = new World(far - 1, block);
                    double stands = far + face + W;
                    check(protocol < 393, protocol, world, stands - 6.0D * Math.ulp(0.3D) - 2.0D * Math.ulp((double) far), true);
                    check(false, protocol, world, stands + 1.0E-9D, true);
                    check(false, protocol, world, stands - 1.0E-9D, true);
                    check(false, protocol, world, far + face + 0.3D, true);
                    check(false, protocol, world, far + face + 0.3D, false);
                }
            }
        }
    }

    /** Stands at {@code z}, is moved {@code push} once, and walks into the row at z 1 or at z -1. */
    private static boolean pushedIn(int protocol, int row, double z, double push) {
        Map<String, Integer> flags = new TreeMap<>();
        World world = new World(row, STONE);
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(phase);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        player.serverPlayerPosLook(nanos, 0.5D, 1.0D, z, 0.0F, 0.0F, 0);
        for (int i = 0; i <= 5; i++) {
            double at = i == 0 ? z : z + push + (row > 0 ? 0.05D : -0.05D) * (i - 1);
            player.clientFlying(nanos, true, 0.5D, 1.0D, at, i == 0, 0.0F, 0.0F, i > 0);
            phase.drain(world, world, false);
            nanos += 50_000_000L;
        }
        return flags.isEmpty();
    }

    /** Put 0.1 into a wall, the client pushes itself out again, to 2.2E-8 inside: from there it walks in. */
    @Test
    void pushedOutOfAWall() {
        double in = 0.5D + W;
        double push = (double) 0.1F;
        for (int protocol : RELEASES) {
            assertEquals(protocol < 393, pushedIn(protocol, 1, in, -push), protocol + "");
        }
        assertEquals(false, pushedIn(47, 1, in, -0.1D), "a push of its own making");
        assertEquals(false, pushedIn(47, 1, in - 1.0E-6D, -push), "not in the wall after it");
        assertEquals(false, pushedIn(47, -1, 0.1D + W, -push), "nothing pushed it");
    }

    /**
     * A move stopped by a block ends at its face, exactly at every whole coordinate and at every face 1 or more from the
     * axis; nearer the last bit may be missing.
     */
    @Test
    void stoppedByABlock() {
        for (int protocol : RELEASES) {
            for (int ulps = -6; ulps <= 6; ulps += 3) {
                double off = ulps * Math.ulp(0.3D);
                check(protocol < 393, protocol, new World(-1, CHEST), -0.0625D + W + off, false);
                check(false, protocol, new World(-1, STONE), W + off, false);
                check(false, protocol, new World(3, CHEST), 3.9375D + W + off, false);
                check(false, protocol, new World(-4, CHEST), -3.0625D + W + off, false);
            }
            check(false, protocol, new World(-1, CHEST), -0.0625D + W - 1.0E-9D, false);
        }
    }
}
