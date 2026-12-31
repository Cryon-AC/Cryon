package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A block that comes after the client's last position: it may be in it by then, which one that walks in is not. */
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

    private final class Cubes implements com.rajozost.anticheat.core.sight.BlockView {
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

    /** Whether going on from {@code x} into the block in the next tick flags; it comes between the two, or was there. */
    private boolean flagsNextTick(int state, double x, boolean comesBetween) {
        flags.clear();
        block = state;
        comesAt = Long.MAX_VALUE;
        at(x - 0.2D);
        at(x - 0.1D);
        comesAt = comesBetween ? now + 2L * TICK : now;
        at(x);
        at(x + 0.091D);
        at(x + 0.1738D);
        return !flags.isEmpty();
    }

    /**
     * Issue 709: a client without its chunk sinks into the ground. When the chunk comes and the one beside it is still
     * missing, {@code pushOutOfBlocks} moves it there by 0.1F a tick, from the middle of a block to 1.5E-8 inside the
     * missing chunk. That one comes, and the client walks on into it.
     */
    @Test
    void aClientAHairInsideABlockThatComesWalksOnIntoIt() {
        PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        ctx.addTickListener(checks);
        Cubes cubes = new Cubes();
        ctx.addTickListener((p, n) -> checks.drain(cubes, world, false));
        ctx.serverJoinGame(0L, SELF);
        double pushed = 1.5D + (double) 0.1F + (double) 0.1F;
        for (int state : new int[] {STONE, SLAB}) {
            assertEquals(false, flagsNextTick(state, pushed, true), "came meanwhile: " + state + " " + flags);
            assertEquals(true, flagsNextTick(state, pushed, false), "was there, the hair is claimed: " + state);
            assertEquals(true, flagsNextTick(state, 1.6999D, true), "not in it when it came: " + state);
        }
    }

    /** Stone from y = 0 down, and one at 2 1 0 once it was sent. */
    private static final class Server implements ClientBlocks.World {
        boolean set;

        @Override
        public int state(int x, int y, int z) {
            return y < 1 || set && x == 2 && y == 1 && z == 0 ? BlockTable.FIRST : 0;
        }

        @Override
        public boolean unsent(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean breaks(int x, int y, int z) {
            return false;
        }

        @Override
        public int block(int x, int y, int z) {
            return 0;
        }

        @Override
        public int handled() {
            return -1;
        }
    }

    /**
     * As {@link #flags} on a modern server, whose blocks and shapes are one view. The client leaves out {@code hidden}
     * positions at {@code x}, and the block comes in the last of them or before it got there.
     */
    private boolean flagsOnModern(double[] boxes, double x, int hidden, boolean cameWhileHidden) {
        flags.clear();
        BlockTable.Builder builder = new BlockTable.Builder();
        builder.add(boxes, boxes, 0.6F, 1F, 1F, 0, 0);
        BlockTable table = builder.build();
        PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
        player.serverVersion(now, Protocols.V1_21_11);
        player.clientVersion(now, Protocols.V1_21_11);
        player.addTickListener(checks);
        player.serverJoinGame(now, SELF);
        Server server = new Server();
        ClientBlocks blocks = new ClientBlocks(table);
        ClientWorld client = new ClientWorld(table, server).of(blocks, Protocols.V1_21_11);
        for (int i = 0; i < hidden + 5; i++) {
            if (i == (cameWhileHidden ? hidden + 1 : 1)) {
                server.set = true;
                blocks.sent(2, 1, 0, BlockTable.FIRST, player.latency().sentSequence());
            }
            player.serverTransaction(now, 0, (short) (-1 - i), false);
            player.clientTransaction(now, 0, (short) (-1 - i), true);
            boolean told = i < 3 || i >= hidden + 3;
            double at = x + 0.1D * (i < 3 ? i - 2 : i - hidden - 2);
            player.clientFlying(now += TICK, told, told ? at : 0.0D, told ? 1.0D : 0.0D, told ? 0.5D : 0.0D, true, 0.0F,
                    0.0F, false);
            blocks.settle(server, player.latency().ackedSequence(), true, checks.answeredBefore(now));
            checks.drain(client, client, false);
        }
        return !flags.isEmpty();
    }

    @Test
    void andOnAModernServer() {
        double[] cube = {0, 0, 0, 1, 1, 1};
        double[] slab = {0, 0, 0, 1, 0.5D, 1};
        for (double[] boxes : new double[][] {cube, slab}) {
            for (int hidden : new int[] {2, 19}) {
                String what = boxes[4] + " high, " + hidden + " left out: ";
                assertEquals(false, flagsOnModern(boxes, 1.69995D, hidden, true), what + "came meanwhile " + flags);
                assertEquals(true, flagsOnModern(boxes, 1.69995D, hidden, false), what + "was there");
                assertEquals(true, flagsOnModern(boxes, 1.6997D, hidden, true), what + "too far away");
            }
            assertEquals(true, flagsOnModern(boxes, 1.69995D, 60, false), "no client leaves out so many");
        }
    }
}
