package com.rajozost.anticheat.core.check.nuker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** NukerA on hand-written dig sequences. */
class NukerChecksTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final NukerChecks checks = new NukerChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    NukerChecksTest() {
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void dig(int action, int x, int y, int z) {
        ctx.clientDigging(t, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t, x, y, z, 31, 0, 0);
        }
    }

    @Test
    void oneBlockPerTickPasses() {
        // Instant-breaking tall grass along a row: a new START every tick, the held button repeating it.
        for (int i = 0; i < 40; i++) {
            dig(ConnectionEvents.DIG_START, i, 64, 2);
            dig(ConnectionEvents.DIG_START, i, 64, 2);
            tick();
        }
        // Switching blocks: ABORT the old one, START the new one; finishing a slow block.
        dig(ConnectionEvents.DIG_START, 0, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 0, 63, 0);
        dig(ConnectionEvents.DIG_START, 1, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 0);
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(43, checks.judgedTicks());
    }

    @Test
    void severalBlocksInOneTickFail() {
        for (int i = 0; i < 3; i++) {
            for (int b = 0; b < 6; b++) {
                dig(ConnectionEvents.DIG_START, b, 64, i);
                dig(ConnectionEvents.DIG_FINISH, b, 64, i);
            }
            tick();
        }
        assertEquals(3, raised.size());
        assertTrue(raised.get(0).detail.contains("6 blocks"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void finishAndStartOfAnotherBlockFail() {
        dig(ConnectionEvents.DIG_FINISH, 0, 64, 0);
        dig(ConnectionEvents.DIG_START, 1, 64, 0);
        tick();
        assertEquals(1, raised.size());
    }
}
