package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A block that comes while the client leaves its positions out: it may be in it by then, which one that walks in is not. */
class ArrivedBlockTest {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 7;
    private static final int STONE = 1 << 4;
    private static final int SLAB = 44 << 4;

    private final List<Violation> flags = new ArrayList<>();
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
    private long now = TICK;
    private long readAt;
    private long comesAt;
    private int block;

    /** The block at 2 64 0 from {@link #comesAt} on. */
    private int blockAt(int x, int y, int z, long nanos) {
        return x == 2 && y == 64 && z == 0 && nanos >= comesAt ? block : 0;
    }

    private final PredictionWorld world = new PredictionWorld() {
        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public void peek(long ackedSequence, long tickNanos) {
            readAt = tickNanos;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int state(int x, int y, int z) {
            return blockAt(x, y, z, readAt);
        }
    };

    private final class Cubes implements com.rajozost.anticheat.core.check.wall.BlockView {
        private long nanos;

        @Override
        public void readAt(long at) {
            nanos = at;
        }

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return blockAt(x, y, z, nanos) == STONE;
        }
    }

    private void at(double x) {
        now += TICK;
        ctx.clientFlying(now, true, x, 64.0D, 0.5D, true, 0.0F, 0.0F, false);
    }

    private void leftOut() {
        now += TICK;
        ctx.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, 0.0F, 0.0F, false);
    }

    /** Whether going on from {@code x} into the block flags, which came in the hidden ticks or before the last position. */
    private boolean flags(int state, double x, boolean cameWhileHidden) {
        flags.clear();
        block = state;
        comesAt = Long.MAX_VALUE;
        at(x - 0.1D);
        at(x - 0.1D);
        comesAt = cameWhileHidden ? now + 2L * TICK : now;
        at(x);
        leftOut();
        leftOut();
        at(x + 0.05D);
        return !flags.isEmpty();
    }

    @Test
    void aClientMayBeInABlockThatCameWhileItsPositionsWereLeftOut() {
        PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        ctx.addTickListener(checks);
        Cubes cubes = new Cubes();
        ctx.addTickListener((p, n) -> checks.drain(cubes, world, false));
        ctx.serverJoinGame(0L, SELF);
        for (int state : new int[] {STONE, SLAB}) {
            assertEquals(false, flags(state, 1.69D, true), "came meanwhile: " + state + " " + flags);
            assertEquals(true, flags(state, 1.69D, false), "was there: " + state);
            assertEquals(true, flags(state, 1.66D, true), "too far away: " + state);
        }
    }
}
