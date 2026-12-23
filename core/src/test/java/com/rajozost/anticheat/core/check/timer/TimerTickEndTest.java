package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.21.2+ client through ViaVersion 5.13+: a flying packet ends every tick, except that a teleport answer counts as
 * the movement of its tick, so a teleport to the last sent position leaves that tick without a flying packet of its
 * own. TimerB gives that tick back; a 1.8 client always sends its own.
 */
class TimerTickEndTest {

    private static final long TICK = 50_000_000L;

    /** 60 s of ticks with a teleport to the same position every {@code every} ticks; returns TimerB's failed ticks. */
    private static long run(boolean tickEnd, int every) {
        return run(tickEnd, every, true);
    }

    private static long run(boolean tickEnd, int every, boolean credit) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0, 769);
        if (tickEnd) {
            ctx.clientTickEnd(0);
        }
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(timer);
        if (credit) {
            ctx.addTeleportAnswerListener(timer);
        }
        ctx.serverJoinGame(1, 1);
        short tx = -1;
        for (int t = 1; t <= 1200; t++) {
            long now = t * TICK;
            ctx.serverTransaction(now - TICK / 2, 0, tx, false);
            ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
            tx--;
            if (t % every == 0) {
                ctx.serverPlayerPosLook(now - 2_000_000L, 0.5D, 64.0D, 0.5D, 0F, 0F, 0);
                ctx.clientFlying(now - 1_000_000L, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, false);
                if (!tickEnd) {
                    ctx.clientFlying(now, false, 0, 0, 0, false, 0F, 0F, true);
                }
            } else {
                ctx.clientFlying(now, false, 0, 0, 0, false, 0F, 0F, true);
            }
        }
        return timer.failedTicks(CheckType.TIMER_B);
    }

    @Test
    void teleportAnswersStandForTheirTick() {
        assertEquals(0L, run(true, 10));
        assertEquals(0L, run(true, 2));
        long without = run(true, 2, false);
        assertTrue(without > 100L, "without the credit the answered ticks are missing: " + without);
    }

    @Test
    void oneEightClientsSendTheirOwnTick() {
        assertEquals(0L, run(false, 10));
    }

    /**
     * ViaVersion's rotation packet before each 1.21+ use-item packet: the only movement of an idle tick (right click
     * held while standing still, every 4th tick, so with the rotation last sent), or one more beside the tick's own
     * flying packet (a turn). Neither fails.
     */
    @Test
    void useRotationsAreNotTicksButMayStandForOne() {
        assertEquals(0L, useEvery4th(false, false)[0]);
        assertEquals(0L, useEvery4th(true, true)[0]);
        // A turn sends a flying packet of its own, so a turned use rotation is never the tick's only one.
        assertTrue(useEvery4th(false, true)[1] > 0L);
    }

    /** TimerA+B+C failures, then TimerB's; {@code turn}: each use has a new rotation. */
    private static long[] useEvery4th(boolean ownFlying, boolean turn) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0, 769);
        ctx.clientTickEnd(0);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(timer);
        ctx.serverJoinGame(1, 1);
        ctx.clientFlying(TICK / 2, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
        short tx = -1;
        for (int t = 1; t <= 1200; t++) {
            long now = t * TICK;
            ctx.serverTransaction(now - TICK / 2, 0, tx, false);
            ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
            tx--;
            if (t % 4 == 0) {
                float yaw = turn ? t : 0F;
                ctx.clientUseRotation(now - 1_000_000L, 0.5D, 64.0D, 0.5D, yaw, 0F, true);
                ctx.clientBlockPlace(now - 900_000L, 255);
                if (ownFlying) {
                    ctx.clientFlying(now, false, 0, 0, 0, true, yaw, 0F, true);
                }
            } else {
                ctx.clientFlying(now, false, 0, 0, 0, false, 0F, 0F, true);
            }
        }
        long b = timer.failedTicks(CheckType.TIMER_B);
        return new long[]{timer.failedTicks(CheckType.TIMER_A) + b + timer.failedTicks(CheckType.TIMER_C), b};
    }
}
