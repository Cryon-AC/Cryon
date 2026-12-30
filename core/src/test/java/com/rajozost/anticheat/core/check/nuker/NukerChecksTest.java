package com.rajozost.anticheat.core.check.nuker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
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
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void dig(int action, int x, int y, int z) {
        ctx.clientRawFields(t, ConnectionEvents.RAW_DIG, action, x, y, z, 1);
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

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void vanillaDigSequencesPassNukerC() {
        // Unknown current block until the first ABORT/FINISH reveals it.
        dig(ConnectionEvents.DIG_ABORT, 9, 9, 9);
        tick();
        // Dig, look away (ABORT the dug block), dig another and finish it.
        dig(ConnectionEvents.DIG_START, 0, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 0, 63, 0);
        dig(ConnectionEvents.DIG_START, 1, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 0);
        tick();
        // Hitting a block, instant-breaking grass elsewhere (ABORT the old one, START the grass, no new current
        // block), then back to the first block: FINISH without a new START, as vanilla does.
        dig(ConnectionEvents.DIG_START, 2, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 2, 63, 0);
        dig(ConnectionEvents.DIG_START, 5, 64, 5);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 2, 63, 0);
        tick();
        // Hitting a block, instant-breaking grass: onPlayerDestroyBlock set the old block's y to -1, so the next ABORT
        // (resetBlockRemoving) names it at y -1 (seen in two traces).
        dig(ConnectionEvents.DIG_START, 3, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 3, 63, 0);
        dig(ConnectionEvents.DIG_START, 6, 64, 6);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 3, -1, 0);
        tick();
        assertEquals(0, count(CheckType.NUKER_C), raised.toString());
        assertEquals(6, checks.wrongJudged());
    }

    @Test
    void finishOfABlockNeverStartedFailsNukerC() {
        dig(ConnectionEvents.DIG_START, 0, 63, 0);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 0, 63, 0);
        tick();
        // Packet mine: FINISH for other blocks without a START.
        for (int i = 1; i <= 3; i++) {
            dig(ConnectionEvents.DIG_FINISH, i, 63, 0);
            tick();
        }
        assertEquals(3, count(CheckType.NUKER_C));
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void nativeProtocolTopLayerRequiresAStart() {
        dig(ConnectionEvents.DIG_ABORT, 1, 63, 2);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 1, 255, 2);
        tick();
        assertEquals(1, count(CheckType.NUKER_C));
    }

    @Test
    void nativeProtocolTopLayerIsARealCandidate() {
        dig(ConnectionEvents.DIG_ABORT, 1, 254, 2);
        tick();
        dig(ConnectionEvents.DIG_START, 1, 255, 2);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 255, 2);
        tick();
        assertEquals(0, count(CheckType.NUKER_C));
        assertEquals(1, checks.wrongJudged());
    }

    @Test
    void nativeProtocolDestroyedPositionIsOnlyAnAbortAlias() {
        dig(ConnectionEvents.DIG_ABORT, 1, 63, 2);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, -1, 2);
        tick();
        assertEquals(1, count(CheckType.NUKER_C));
    }

    @Test
    void legacyProtocolRetainsByteSentinel() {
        ctx.clientVersion(t, 5);
        dig(ConnectionEvents.DIG_ABORT, 1, 63, 2);
        tick();
        dig(ConnectionEvents.DIG_ABORT, 1, 255, 2);
        tick();
        assertEquals(0, count(CheckType.NUKER_C));
        assertEquals(1, checks.wrongJudged());
    }

    @Test
    void tooManyStartsMakeTheBlockUnknown() {
        dig(ConnectionEvents.DIG_START, 0, 63, 0);
        dig(ConnectionEvents.DIG_ABORT, 0, 63, 0);
        tick();
        for (int i = 0; i <= NukerChecks.CANDIDATES; i++) {
            dig(ConnectionEvents.DIG_START, 10 + i, 64, 0);
            tick();
        }
        dig(ConnectionEvents.DIG_FINISH, 50, 63, 0);
        tick();
        assertEquals(0, count(CheckType.NUKER_C));
    }

    @Test
    void airOrLiquidFailsNukerB() {
        checks.dugBlock(ctx, 0, 63, 0, 1 << 4, false);
        checks.dugBlock(ctx, 0, 63, 0, 0, false);
        checks.dugBlock(ctx, 0, 63, 0, 9 << 4, true);
        assertEquals(2, count(CheckType.NUKER_B));
        assertTrue(raised.get(raised.size() - 1).confirmed);
        assertEquals(3, checks.airJudged());
    }
    @Test
    void distinctBlockBoundaryAndPerTickReset() {
        dig(ConnectionEvents.DIG_START, 0, 64, 0);
        dig(ConnectionEvents.DIG_FINISH, 0, 64, 0);
        dig(ConnectionEvents.DIG_ABORT, 1, 64, 0);
        tick();
        assertEquals(0, count(CheckType.NUKER_A));
        assertEquals(1, checks.judgedTicks());
        dig(ConnectionEvents.DIG_START, 0, 64, 0);
        dig(ConnectionEvents.DIG_START, 1, 64, 0);
        tick();
        assertEquals(1, count(CheckType.NUKER_A));
        dig(ConnectionEvents.DIG_START, 1, 64, 0);
        tick();
        assertEquals(1, count(CheckType.NUKER_A));
        assertEquals(3, checks.judgedTicks());
    }

    @Test
    void emptyAndAbortOnlyTicksAreNotJudged() {
        for (int i = 0; i < 10; i++) {
            dig(ConnectionEvents.DIG_ABORT, i, 64, 0);
            tick();
            tick();
        }
        assertEquals(0, checks.judgedTicks());
        assertEquals(0, count(CheckType.NUKER_A));
    }

    @Test
    void repeatedSamePositionDoesNotIncreaseBlockCountInCreative() {
        ctx.serverGameMode(t, 1);
        for (int i = 0; i < 20; i++) {
            dig(ConnectionEvents.DIG_START, i, 64, 0);
            dig(ConnectionEvents.DIG_START, i, 64, 0);
            tick();
        }
        assertEquals(20, checks.judgedTicks());
        assertEquals(0, count(CheckType.NUKER_A));
    }

    /** A modern server's world goes on below y 0. */
    @Test
    void digsBelowZeroOnAModernServer() {
        ctx.serverVersion(t, Protocols.V1_21_11);
        ctx.clientVersion(t, Protocols.V1_21_11);
        ctx.clientTickEnd(t);
        for (int y = -60; y < -50; y++) {
            dig(ConnectionEvents.DIG_START, 4, y, 2);
            endOfTick();
            dig(ConnectionEvents.DIG_ABORT, 4, y, 2);
            dig(ConnectionEvents.DIG_START, 5, y, 2);
            endOfTick();
            dig(ConnectionEvents.DIG_FINISH, 5, y, 2);
            endOfTick();
        }
        assertEquals(0, checks.failures(CheckType.NUKER_A));
        assertEquals(0, checks.failures(CheckType.NUKER_C));
        dig(ConnectionEvents.DIG_FINISH, 6, -50, 2);
        assertEquals(1, checks.failures(CheckType.NUKER_C));
        dig(ConnectionEvents.DIG_START, 7, -50, 2);
        endOfTick();
        assertEquals(1, checks.failures(CheckType.NUKER_A));
    }

    private void endOfTick() {
        tick();
        ctx.clientTickDone(t);
    }
}
