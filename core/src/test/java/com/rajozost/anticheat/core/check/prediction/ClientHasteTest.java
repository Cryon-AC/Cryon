package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/**
 * Haste for a dug block's start break: the client keeps a Haste the server removed until it has processed the
 * removal (the transaction after it is answered), so the bound PredictionA uses stays at the old level until then.
 */
class ClientHasteTest {

    /** Stone below y=0, air above; records the Haste bound of every drained tick. */
    static final class World implements PredictionWorld {
        final List<Integer> haste = new ArrayList<>();

        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean mayFly() {
            return false;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public void clientHaste(int amplifier) {
            haste.add(amplifier);
        }
    }

    @Test
    void removedHasteStaysUntilProcessed() {
        World w = new World();
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> { });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addTickListener((p, nanos) -> checks.drain(w));
        ctx.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        short id = -1;
        // Haste II, processed: the transaction after it answered.
        ctx.serverEntityEffect(nanos, 1, 3, 1);
        ctx.serverTransaction(nanos, 0, id, false);
        ctx.clientTransaction(nanos + 1, 0, id, true);
        id--;
        nanos = ticks(ctx, nanos, 20);
        // Removed on the server; the client has not answered the transaction after it yet.
        ctx.serverRemoveEntityEffect(nanos, 1, 3);
        ctx.serverTransaction(nanos, 0, id, false);
        nanos = ticks(ctx, nanos, 20);
        ctx.clientTransaction(nanos, 0, id, true);
        nanos = ticks(ctx, nanos, 20);
        List<Integer> h = w.haste;
        // Drained ticks lag the newest by the lookahead: the first ones of each phase are the phase before's.
        assertEquals(1, (int) h.get(h.size() - 25), h.toString());
        assertEquals(-1, (int) h.get(h.size() - 1), h.toString());
        assertEquals(1, (int) h.get(10), h.toString());
    }

    private static long ticks(PlayerContext ctx, long nanos, int n) {
        for (int i = 0; i < n; i++) {
            ctx.clientFlying(nanos, true, 0.5, 0.0, 0.5, true, 0.0F, 0.0F, true);
            nanos += 50_000_000L;
        }
        return nanos;
    }
}
