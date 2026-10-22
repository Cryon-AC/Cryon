package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryChecksTest {

    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final InventoryChecks checks = new InventoryChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private double x;

    InventoryChecksTest() {
        ctx.addTickListener(checks);
    }

    private void move(double speed, int ticks) {
        for (int i = 0; i < ticks; i++) {
            x += speed;
            nanos += TICK;
            ctx.clientFlying(nanos, true, x, 64, 0, false, 0, 0, true);
        }
    }

    /** Walking speed for {@code ticks}, then friction on the ground (0.546 per tick) for {@code ticks}. */
    private void coast(double speed, int ticks) {
        for (int i = 0; i < ticks; i++) {
            speed *= 0.546D;
            move(speed, 1);
        }
    }

    @Test
    void walkingWithTheInventoryOpenFails() {
        move(0.22D, 20);
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        move(0.22D, 40);
        ctx.clientCloseWindow(nanos, 0);
        assertTrue(checks.failures() >= 3, "failures " + checks.failures());
        assertTrue(checks.violations() > 0);
    }

    @Test
    void coastingAfterOpeningPasses() {
        for (int i = 0; i < 10; i++) {
            move(0.28D, 20);
            ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
            coast(0.28D, 10);
            ctx.clientWindowClick(nanos, 0, 36, 0, 0);
            move(0.0D, 10);
            ctx.clientCloseWindow(nanos, 0);
        }
        // The close is seen on the next tick.
        move(0.0D, 1);
        assertEquals(0, checks.failures());
        assertEquals(10, checks.windowsJudged());
    }

    @Test
    void walkingWithAServerWindowCountsOnlyOnceClicked() {
        ctx.serverOpenWindow(nanos, 3);
        move(0.22D, 30);
        assertEquals(0, checks.failures());
        ctx.clientWindowClick(nanos, 3, 0, 0, 0);
        move(0.22D, 10);
        assertTrue(checks.failures() > 0);
    }
}
