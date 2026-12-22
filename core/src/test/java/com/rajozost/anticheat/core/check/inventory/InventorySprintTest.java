package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** InventoryWalkD: a window click or close while still sprinting after a whole tick with the window open. */
class InventorySprintTest {

    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final InventoryChecks checks = new InventoryChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private double x;

    InventorySprintTest() {
        ctx.addTickListener(checks);
        ctx.addWindowListener(checks);
    }

    private void tick() {
        x += 0.1D;
        nanos += TICK;
        ctx.clientFlying(nanos, true, x, 64, 0, false, 0, 0, true);
    }

    private void sneak(boolean on) {
        ctx.clientEntityAction(nanos, on ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING);
    }

    private void sprint(boolean on) {
        ctx.clientEntityAction(nanos, on ? ConnectionEvents.ACTION_START_SPRINTING : ConnectionEvents.ACTION_STOP_SPRINTING);
    }

    @Test
    void vanillaStopsTheSprintBeforeTheFirstClick() {
        for (int i = 0; i < 20; i++) {
            sprint(true);
            tick();
            // E: C16, the screen opens, the same tick's world update stops the sprint.
            ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
            sprint(false);
            tick();
            ctx.clientWindowClick(nanos, 0, 36, 0, 0);
            tick();
            ctx.clientCloseWindow(nanos, 0);
            tick();
        }
        assertEquals(0, checks.failuresD());
        assertEquals(40, checks.sprintClicksJudged());
    }

    @Test
    void serverWindowClickedInItsFirstTickIsNotJudged() {
        sprint(true);
        tick();
        // The chest's S2D is processed before the tick; a buffered click lands before the world update stops the sprint.
        ctx.serverOpenWindow(nanos, 3);
        ctx.clientWindowClick(nanos, 3, 0, 0, 0);
        sprint(false);
        tick();
        ctx.clientWindowClick(nanos, 3, 1, 0, 0);
        tick();
        assertEquals(0, checks.failuresD());
    }

    @Test
    void screenClosedWithoutAPacketDoesNotArmANewServerWindow() {
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        tick();
        // A portal closes the inventory without C0D; the player sprints again, then a chest opens and is clicked and
        // closed in its first tick, before the world update stops the sprint.
        sprint(true);
        tick();
        ctx.serverOpenWindow(nanos, 4);
        ctx.clientWindowClick(nanos, 4, 0, 0, 0);
        ctx.clientCloseWindow(nanos, 4);
        tick();
        assertEquals(0, checks.failuresD());
        assertEquals(0, checks.sprintClicksJudged());
    }

    @Test
    void sneakReleasedWithTheScreenPassesAndKeptFails() {
        sneak(true);
        tick();
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        sneak(false);
        tick();
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        ctx.clientCloseWindow(nanos, 0);
        tick();
        assertEquals(0, checks.failuresD());
        sneak(true);
        tick();
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        tick();
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        assertEquals(1, checks.failuresD());
        assertEquals(3, checks.sprintClicksJudged());
    }

    @Test
    void invMoveKeepsSprintingAndFails() {
        sprint(true);
        tick();
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        tick();
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        tick();
        ctx.clientWindowClick(nanos, 0, 37, 0, 0);
        tick();
        ctx.clientCloseWindow(nanos, 0);
        assertEquals(3, checks.failuresD());
    }
}
