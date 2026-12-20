package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.GameModeTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link PlayerContext#digging()} follows {@code PlayerControllerMP.isHittingBlock}, so later swings count as clicks. */
class DigClickTest {

    private static final int STONE = 1;
    private static final int TALL_GRASS = 31;
    private static final int SLIME = 165;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Integer> clicks = new ArrayList<>();
    private long t = 10;

    private void start(boolean legacy) {
        if (legacy) {
            ctx.clientVersion(0, 5);
        }
        ctx.addTickListener((p, nanos) -> clicks.add(p.clicksThisTick()));
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 30F, true);
    }

    private void dig(int action, int blockId) {
        ctx.clientDigging(t++, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t++, 1, 63, 1, blockId, 0, 0);
        }
    }

    /** Ticks with one swing each, past the block-hit window after the last dig packet; their clicks. */
    private int clicksOverIdleTicks() {
        clicks.clear();
        for (int i = 0; i < 10; i++) {
            ctx.clientSwing(t++);
            tick();
        }
        return clicks.stream().mapToInt(Integer::intValue).sum();
    }

    @Test
    void instantBreakDoesNotStopClickCounting() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, TALL_GRASS);
        tick();
        assertFalse(ctx.digging(), "clickBlock breaks hardness 0 at once and sends no ABORT later");
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    @Test
    void slowBlockDigsUntilAbortOrFinish() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        assertTrue(ctx.digging());
        assertEquals(0, clicksOverIdleTicks(), "holding the button on stone swings every tick");
        dig(ConnectionEvents.DIG_ABORT, STONE);
        tick();
        assertFalse(ctx.digging());
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    @Test
    void instantBreakWhileHittingKeepsTheHit() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        // The crosshair passes over grass: clickBlock sends ABORT for the stone, START for the grass, and stays
        // isHittingBlock on the stone; back on it, onPlayerDamageBlock goes on without a packet.
        dig(ConnectionEvents.DIG_ABORT, STONE);
        dig(ConnectionEvents.DIG_START, TALL_GRASS);
        tick();
        assertTrue(ctx.digging());
        assertEquals(0, clicksOverIdleTicks());
        dig(ConnectionEvents.DIG_FINISH, STONE);
        tick();
        assertFalse(ctx.digging());
    }

    @Test
    void creativeStartsSendNoAbort() {
        start(false);
        ctx.serverGameMode(t++, GameModeTracker.CREATIVE);
        ctx.serverTransaction(t++, 0, (short) -1, false);
        ctx.clientTransaction(t++, 0, (short) -1, true);
        tick();
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        assertFalse(ctx.digging());
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    @Test
    void legacyClientDigsTheBlockViaRewindShowsIt() {
        // Slime (hardness 0 in 1.8) is lime stained glass (0.3) on a 1.7 client: not broken at once.
        start(true);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, SLIME);
        tick();
        assertTrue(ctx.digging());
    }

    @Test
    void joinMakesANewController() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        ctx.serverJoinGame(t++, 1);
        assertFalse(ctx.digging());
    }

    @Test
    void respawnKeepsTheController() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        ctx.serverRespawn(t++);
        assertTrue(ctx.digging(), "resetBlockRemoving sends the ABORT after the respawn");
    }
}
