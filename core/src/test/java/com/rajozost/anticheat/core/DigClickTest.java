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

    /** The look from the feet at (0.5, 64, 0.5) onto the middle of the block at 1, 63, 1, and one past it. */
    private static final float ON_BLOCK_YAW = -45F;
    private static final float ON_BLOCK_PITCH = 56F;

    private void lookTick(float yaw, float pitch) {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    @Test
    void resumedDigSwingsAreNoClicks() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        dig(ConnectionEvents.DIG_ABORT, STONE);
        for (int i = 0; i < 10; i++) {
            lookTick(90F, -40F);
        }
        clicks.clear();
        // Back on the block, the button still held: it swings every tick with no START.
        for (int i = 0; i < 40; i++) {
            ctx.clientSwing(t++);
            lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        }
        assertEquals(0, clicks.stream().mapToInt(Integer::intValue).sum(), clicks.toString());
        // Looking elsewhere a swing is a click (from the second tick on: the pick may use the last packet's look); back
        // on the block the held button swings on.
        lookTick(90F, -40F);
        clicks.clear();
        ctx.clientSwing(t++);
        lookTick(90F, -40F);
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        assertEquals(java.util.Arrays.asList(1, 0, 0), clicks);
        // Its FINISH ends it.
        dig(ConnectionEvents.DIG_FINISH, STONE);
        tick();
        for (int i = 0; i < 6; i++) {
            lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        }
        clicks.clear();
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        assertEquals(java.util.Arrays.asList(1), clicks);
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
