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

    @Test
    void clickInFlightWhenTheServerClosesTheWindowOpensNothing() {
        ctx.serverTransaction(nanos, 0, (short) -1, false);
        ctx.clientTransaction(nanos, 0, (short) -1, true);
        ctx.serverOpenWindow(nanos, 3);
        ctx.serverCloseWindow(nanos, 3);
        ctx.clientWindowClick(nanos, 3, 0, 0, 0); // sent before the client saw the S2E, which it answers with nothing
        ctx.serverTransaction(nanos, 0, (short) -2, false);
        ctx.clientTransaction(nanos, 0, (short) -2, true);
        move(0.22D, 40);
        assertEquals(0, checks.failures());
        // A click after the client certainly saw the close does.
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        move(0.22D, 40);
        assertTrue(checks.failures() > 0);
    }

    private void look(float yaw, float pitch, int ticks) {
        for (int i = 0; i < ticks; i++) {
            nanos += TICK;
            ctx.clientFlying(nanos, false, 0, 0, 0, true, yaw, pitch, true);
        }
    }

    @Test
    void turningWithTheInventoryOpenFailsInventoryWalkB() {
        look(10, 0, 5);
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        look(10, 0, 3);
        look(25, 5, 1);
        assertEquals(1, checks.failuresB());
        // One failure per proven window: further turns wait for a new proof.
        look(40, 5, 3);
        assertEquals(1, checks.failuresB());
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        look(40, 5, 1);
        look(55, 5, 1);
        assertEquals(2, checks.failuresB());
        assertTrue(checks.violationsB() > 0);
    }

    @Test
    void turningInTheTickTheWindowOpensOrClosesPasses() {
        for (int i = 0; i < 20; i++) {
            look(i * 3, 0, 2);
            // The proof's tick: the frames before it turned with the mouse.
            ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
            look(i * 3 + 1, 1, 1);
            look(i * 3 + 1, 1, 5);
            // The close tick and after.
            ctx.clientCloseWindow(nanos, 0);
            look(i * 3 + 2, 2, 2);
        }
        // A server window counts only once clicked: the click's tick may still turn.
        ctx.serverOpenWindow(nanos, 4);
        look(70, 0, 3);
        ctx.clientWindowClick(nanos, 4, 0, 0, 0);
        look(75, 0, 1);
        look(75, 0, 5);
        assertEquals(0, checks.failuresB());
        assertTrue(checks.turnTicksJudged() > 100);
    }

    @Test
    void aServerTeleportWithTheWindowOpenPasses() {
        look(10, 0, 3);
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        look(10, 0, 3);
        ctx.serverPlayerPosLook(nanos, 0, 64, 0, 90, 0, 0);
        ctx.serverTransaction(nanos, 0, (short) -1, false);
        ctx.clientTransaction(nanos, 0, (short) -1, true);
        nanos += TICK;
        ctx.clientFlying(nanos, true, 0, 64, 0, true, 90, 0, false);
        look(90, 0, 3);
        assertEquals(0, checks.failuresB());
    }

    /**
     * The line down is frozen for longer than the grace, five times in one window: each knockback comes with the answer
     * to the transaction after it. Until 2026-12-28 its first tick then counted as walking.
     */
    @Test
    void knockbackAfterAFrozenLinePasses() {
        ctx.serverJoinGame(nanos, 1);
        short id = -1;
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        for (int hit = 0; hit < 6; hit++) {
            ctx.serverTransaction(nanos, 0, id, false);
            ctx.clientTransaction(nanos, 0, id--, true);
            ctx.serverEntityVelocity(nanos, 1, 3200, 2000, 0);
            ctx.serverTransaction(nanos, 0, id, false);
            move(0.0D, 25);
            ctx.clientTransaction(nanos, 0, id--, true);
            move(0.4D, 1);
            double speed = 0.4D;
            for (int i = 0; i < 25; i++) {
                speed *= 0.91D;
                move(speed, 1);
            }
        }
        assertEquals(0, checks.failures());
    }
}
