package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** InventoryWalkA/B for 1.9+ clients: spans that may hold several ticks, a close and reopen within one span. */
class InventoryVersionTest {

    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final InventoryChecks checks = new InventoryChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private double x;

    private void join(int protocol) {
        ctx.addTickListener(checks);
        ctx.addWindowListener(checks);
        ctx.clientVersion(0, protocol);
    }

    /** {@code spans} flying packets {@code ticksPerSpan} ticks apart, each {@code perSpan} blocks further. */
    private void move(double perSpan, int spans, int ticksPerSpan) {
        for (int i = 0; i < spans; i++) {
            x += perSpan;
            nanos += TICK * ticksPerSpan;
            ctx.clientFlying(nanos, true, x, 64, 0, false, 0, 0, true);
        }
    }

    private void look(float yaw, int ticks) {
        for (int i = 0; i < ticks; i++) {
            nanos += TICK;
            ctx.clientFlying(nanos, false, 0, 0, 0, true, yaw, 0, true);
        }
    }

    @Test
    void spansThatMayHoldSeveralTicksAreNotJudgedA() {
        join(316); // 1.11.2: C16, skips idle ticks
        move(0.22D, 25, 1);
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        // 0.3 blocks every two ticks: a coast of 0.16 then 0.14 could give it.
        move(0.3D, 20, 2);
        assertEquals(0, checks.failures());
        ctx.clientCloseWindow(nanos, 0);
        move(0.0D, 1, 1);
    }

    @Test
    void walkingATickAtATimeFailsA() {
        join(316);
        move(0.22D, 25, 1);
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        move(0.22D, 40, 1);
        assertTrue(checks.failures() >= 3, "failures " + checks.failures());
    }

    /** A coast with {@code kept} of the speed and {@code push} added every tick. */
    private void coast(double speed, double kept, double push, int ticks) {
        for (int i = 0; i < ticks; i++) {
            speed = speed * kept + push;
            move(speed, 1, 1);
        }
    }

    @Test
    void swimmingAlongTheGroundInACurrentIsNotWalkingA() {
        join(754); // 1.16.5: sprint stays without input while swimming on the ground
        move(0.25D, 25, 1);
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        coast(0.25D, 0.9D, 0.014D, 40);
        assertEquals(0, checks.failures());
        assertEquals(0, checks.maxWalkingTicks());
    }

    @Test
    void aSteadyWalkFailsAForAClientThatSwims() {
        join(754);
        move(0.2159D, 25, 1);
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        move(0.2159D, 40, 1);
        assertTrue(checks.failures() >= 3, "failures " + checks.failures());
    }

    @Test
    void closeAndReopenInOneSpanIsNotJudgedB() {
        join(340); // 1.12.2: the own inventory is proven by a click
        look(10, 3);
        ctx.clientWindowClick(nanos, 0, 36, 0, 0);
        look(10, 3);
        // Closed, turned with the mouse, reopened and clicked before the next flying packet.
        ctx.clientCloseWindow(nanos, 0);
        ctx.clientWindowClick(nanos, 0, 37, 0, 0);
        look(40, 1);
        assertEquals(0, checks.failuresB());
        look(70, 1);
        assertEquals(1, checks.failuresB());
    }
}
