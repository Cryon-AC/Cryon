package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link TurnedFrames}: what a 1.7 client's ticks prove of when its frames began, one tick per 50 (its clocks). */
class TurnedFramesTest {

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "1.7");
    private final TurnedFrames frames = new TurnedFrames();
    private long tick;
    private long proven;

    TurnedFramesTest() {
        player.clientVersion(0L, Protocols.V1_7_6);
        player.addTickListener((p, nanos) -> proven = frames.next(p, 50L * tick, 50L));
    }

    /** The next tick, which looks to {@code yaw}: what is proven of the ticks before it. */
    private long tick(float yaw) {
        tick++;
        player.clientFlying(tick, true, 0.5D, 64.0D, 0.5D, true, yaw, 0F, true);
        return proven;
    }

    @Test
    void aTurnEndsTheFrame() {
        for (int i = 0; i < 9; i++) {
            assertTrue(tick(0F) < 0L, "the ticks of the frame before the first one are not known");
        }
        tick(0F);
        tick(0F);
        // Tick 11 may be the first of a frame of ten: only nine ticks less than what the tick before it proved is sure.
        assertEquals(50L * 10 - 450L, tick(0F));
        // Tick 12 ended its frame, which had ten ticks at most: it began after tick 2.
        assertEquals(50L * 2, tick(1F));
        // Tick 13 was a frame of its own, which began after tick 12.
        assertEquals(50L * 12, tick(2F));
        // Tick 14 was not the last one of its frame, for all that is known.
        assertEquals(50L * 13 - 450L, tick(2F));
    }

    /** {@code S08} is handled within a tick: the look it sets is no new frame's. */
    @Test
    void aTeleportIsNoTurn() {
        for (int i = 0; i < 12; i++) {
            tick(0F);
        }
        player.serverPlayerPosLook(tick, 8.5D, 64.0D, 8.5D, 90F, 0F, 0);
        player.clientFlying(tick, true, 8.5D, 64.0D, 8.5D, true, 90F, 0F, false);
        assertEquals(50L * 11 - 450L, tick(90F));
    }

    /** {@code EntityHorse.mount} gives the player the horse's look, in the tick of the click. */
    @Test
    void aHorseIsNoTurn() {
        for (int i = 0; i < 12; i++) {
            tick(0F);
        }
        frames.clicksEntity();
        assertEquals(50L * 11 - 450L, tick(90F));
        assertEquals(50L * 3, tick(91F), "the mouse again: the frame of ten ticks at most is over");
    }
}
