package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.stream.IntStream;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/**
 * A 1.19+ client goes back to where it stood when it changed a block only if the server brings one back around it: a
 * click in the open is no way back out of a fall.
 */
class PutBackClickTest {

    /** A floor at 0, and what the server holds above it (the client has air there). */
    private static final class World implements PredictionWorld {
        int above;

        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public int serverState(int x, int y, int z) {
            return y < 0 ? 1 << 4 : above << 4;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private static final int[] EVERY = IntStream.range(0, 40).toArray();

    private long nanos = 1_000_000_000L;
    private short transaction = -1;

    private void tick(PlayerContext player, double y, boolean ground) {
        short id = transaction--;
        player.serverTransaction(nanos, 0, id, false);
        player.clientTransaction(nanos, 0, id, true);
        player.clientFlying(nanos, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, ground);
        nanos += 50_000_000L;
    }

    /**
     * The PredictionA failures of 20 jumps, each of them once back to where it was four ticks before; clicks at the block around it in
     * {@code clicks} of its ticks.
     */
    private long failures(int protocol, int above, boolean back, int... clicks) {
        World world = new World();
        world.above = above;
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> { });
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(checks);
        player.addMotionListener(checks);
        player.addTickListener((p, n) -> checks.drain(world));
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        for (int i = 0; i < 60; i++) {
            tick(player, 0.0D, true);
        }
        for (int jump = 0; jump < 20; jump++) {
            double[] was = new double[40];
            double y = 0.0D;
            double motion = 0.42F;
            for (int i = 0; i < was.length && (i == 0 || y > 0.0D); i++) {
                int tick = i;
                if (IntStream.of(clicks).anyMatch(c -> c == tick)) {
                    player.clientBlockPlace(nanos, 1);
                    player.placeTarget(nanos, 0, (int) Math.floor(y), 0, 8, 8, 8);
                }
                if (back && i == 8) {
                    y = was[4];
                }
                y = Math.max(0.0D, y + motion);
                was[i] = y;
                motion = (motion - 0.08D) * 0.98F;
                tick(player, y, y == 0.0D);
            }
            for (int i = 0; i < 10; i++) {
                tick(player, 0.0D, true);
            }
        }
        return checks.failures();
    }

    @Test
    void aClickInTheOpenIsNoWayBack() {
        for (int protocol : new int[] {759, 763, 767, 774}) {
            assertEquals(0L, failures(protocol, 0, false, EVERY), protocol + ": jumps and clicks");
            long without = failures(protocol, 0, true);
            assertTrue(without >= 20L, protocol + ": back without a click fails " + without);
            assertTrue(failures(protocol, 0, true, EVERY) >= without, protocol + ": back with a click every tick");
            assertTrue(failures(protocol, 0, true, 5) >= without, protocol + ": back with a click there");
        }
    }

    @Test
    void outOfABlockTheServerHoldsItIs() {
        for (int protocol : new int[] {759, 763, 767, 774}) {
            assertEquals(0L, failures(protocol, 1, true, 5), protocol + "");
        }
    }
}
