package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sight.BlockView;

import org.junit.jupiter.api.Test;

/** Down through a floor one block thick, however little: the server does not know how low the client's pose is. */
class FloorClipPhaseTest {

    private static final int STONE = 1 << 4;
    private static final int SLAB = 44 << 4;
    private static final int[] RELEASES = {5, 47, 107, 340, 404, 477, 767, 774};

    /** Air with a floor of {@code block} in the cells at y 80. */
    private static final class Floor implements PredictionWorld, BlockView {
        final int block;

        Floor(int block) {
            this.block = block;
        }

        @Override
        public boolean legacy() {
            return false;
        }

        @Override
        public int state(int x, int y, int z) {
            return y == 80 ? block : 0;
        }

        @Override
        public boolean solid(int x, int y, int z, long acked) {
            return state(x, y, z) == STONE;
        }

        @Override
        public void at(long acked) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    @Test
    void everyDepthFails() {
        for (int release : RELEASES) {
            for (int block : new int[] {STONE, SLAB}) {
                double top = block == STONE ? 81.0D : 80.5D;
                for (int depth = 1; depth <= 40; depth++) {
                    assertEquals(1, down(release, new Floor(block), top, depth / 10.0D).size(),
                            release + ": " + depth / 10.0D + " into " + (block == STONE ? "stone" : "a slab"));
                }
            }
        }
    }

    /** What fails when a player who stands at {@code y} is {@code depth} lower a tick later. */
    private static List<String> down(int release, Floor world, double y, double depth) {
        List<String> failed = new ArrayList<>();
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
        PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, v -> failed.add(v.check + " " + v.detail));
        player.clientVersion(0L, release);
        player.addTickListener(checks);
        player.serverJoinGame(0L, 1);
        for (int tick = 1; tick <= 3; tick++) {
            player.clientFlying(tick * 50_000_000L, true, 0.5D + tick * 0.1D, tick < 3 ? y : y - depth, 0.5D, true,
                    0.0F, 0.0F, false);
        }
        checks.drain(world, world, false);
        return failed;
    }
}
