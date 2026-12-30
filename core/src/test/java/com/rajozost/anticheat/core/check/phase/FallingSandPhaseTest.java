package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sight.BlockView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A player stands on sand that begins to fall. Its client takes the sand away itself when the falling block's entity comes
 * and drops in its next tick; the server sends the change a tick after the entity. Numbers from a real trace, where the
 * server ran two ticks at once.
 */
class FallingSandPhaseTest {

    private static final long TICK = 50_000_000L;
    private static final int RED_SAND = 12 << 4 | 1;
    private static final int X = 4;
    private static final int Y = 137;
    private static final int Z = 8;
    private static final double[] FALL = {137.9215999984741D, 137.76636799395752D, 137.53584062504456D};

    private final List<Violation> flags = new ArrayList<>();
    private final char[] section = new char[4096];
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
    private final PlayerBlocks blocks = new PlayerBlocks(null);
    private final WorldBlocks world = new WorldBlocks(new WorldBlocks.Source() {
        @Override
        public char[] section(int x, int y, int z) {
            return x == X >> 4 && y == Y >> 4 && z == Z >> 4 ? section : WorldBlocks.EMPTY;
        }

        @Override
        public int unsent(int x, int y, int z, short[] out) {
            return 0;
        }
    }, -1);
    private final BlockView view = new BlockView() {
        private long nanos;

        @Override
        public void readAt(long at) {
            nanos = at;
        }

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return blocks.exact(x, y, z, ackedSequence, nanos) >>> 4 == RED_SAND >>> 4;
        }
    };
    private final PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, flags::add);
    private int tick;
    private long now = TICK;

    private void serverTick() {
        if (tick > 0) {
            blocks.take(world);
            world.harvest(tick - 1, false);
            world.near(X, Y, Z);
            blocks.drain(world);
            phase.drain(view, false);
        }
        ctx.serverTransaction(now, 0, (short) -(tick + 1), false);
        blocks.tickBegins(tick++, ctx.latency().sentSequence());
    }

    private void clientTick(double y) {
        ctx.clientTransaction(now + 10L, 0, (short) -tick, true);
        blocks.flying(0.0F, 0.0F, now + 20L);
        ctx.clientFlying(now + 20L, true, X + 0.81D, y, Z + 0.31D, false, 0.0F, 0.0F, y == 138.0D);
        now += TICK;
    }

    private void play(boolean falls) {
        section[(Y & 15) << 8 | Z << 4 | X] = (char) RED_SAND;
        world.near(X, Y, Z);
        ctx.addTickListener(phase);
        ctx.serverJoinGame(0L, 7);
        blocks.newWorld(ctx.latency().sentSequence(), false);
        for (int i = 0; i < 5; i++) {
            serverTick();
            clientTick(138.0D);
        }
        serverTick();
        if (falls) {
            blocks.falls(X, Y, Z, RED_SAND >>> 4, ctx.latency().sentSequence(), now + 1L);
        }
        clientTick(138.0D);
        // The server's next tick is late: this one the client begins before the change is sent.
        clientTick(FALL[0]);
        serverTick();
        if (falls) {
            section[(Y & 15) << 8 | Z << 4 | X] = 0;
            blocks.packet(now + 1L);
            blocks.sent(X, Y, Z, 0, ctx.latency().sentSequence());
        }
        clientTick(FALL[1]);
        serverTick();
        clientTick(FALL[2]);
        serverTick();
        clientTick(FALL[2]);
        serverTick();
    }

    @Test
    void theClientFallsBeforeTheServerSaysTheSandIsGone() {
        play(true);
        assertEquals(0, flags.size(), () -> flags.get(0).detail);
        assertEquals(3, phase.judged());
    }

    @Test
    void sinkingIntoSandThatStaysIsPhase() {
        play(false);
        assertEquals("moved 0.0784 into solid block 4,137,8", flags.get(0).detail);
    }
}
