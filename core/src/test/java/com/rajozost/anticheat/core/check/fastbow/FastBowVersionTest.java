package com.rajozost.anticheat.core.check.fastbow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** FastBowB for clients that skip idle ticks (1.9-1.21.1): only spans proven one tick. */
class FastBowVersionTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final FastBowChecks checks = new FastBowChecks(CheckConfig::defaults, raised::add,
            new TimerChecks(CheckConfig::defaults, v -> { }));
    private long t = 10 * MS;
    private float yaw = 30F;
    private float pitch = 5F;

    FastBowVersionTest() {
        ctx.addItemUseListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.clientVersion(0, 340);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientTransaction(0, 0, (short) -1, true);
        regular();
    }

    /** A second of turning ticks a tick apart: the spans after it are proven one tick. */
    private void regular() {
        for (int i = 0; i < SkippedTicks.WINDOW + 1; i++) {
            yaw += 0.5F;
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private void draw() {
        ctx.traceItemUse(t, ConnectionEvents.USE_BOW);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        regular();
    }

    private long failures() {
        return raised.stream().filter(v -> v.check == CheckType.FASTBOW_B).count();
    }

    @Test
    void releaseInALongerSpanIsNotJudged() {
        draw();
        float oldYaw = yaw;
        yaw += 40F;
        tick();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        // Held a tick without a packet, then back.
        t += 50 * MS;
        yaw = oldYaw;
        tick();
        assertEquals(0, failures());
        draw();
        oldYaw = yaw;
        yaw += 40F;
        tick();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        yaw = oldYaw;
        tick();
        assertEquals(1, failures());
    }
}
