package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** PacketOrderD: inventory key, drop key, window input and clicks in runTick's order. PacketOrderE: one shift state. */
class PacketOrderInventoryTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final PacketOrderChecks checks = new PacketOrderChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    PacketOrderInventoryTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void open() {
        ctx.clientStatus(t, ConnectionEvents.STATUS_OPEN_INVENTORY);
    }

    private void drop() {
        ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
    }

    private void attack() {
        ctx.clientSwing(t);
        ctx.clientAttack(t, 7);
    }

    private void click() {
        ctx.clientWindowClick(t, 0, 36, 0, 0);
    }

    private void close() {
        ctx.clientCloseWindow(t, 0);
    }

    private long failures() {
        return checks.failures(CheckType.PACKETORDER_D);
    }

    @Test
    void runTickOrderPasses() {
        // Inventory key, drop key, then the clicks.
        open();
        drop();
        attack();
        ctx.clientDigging(t, ConnectionEvents.DIG_ABORT);
        tick();
        // GuiInventory takes input at the tick start; it lets runTick release the item and abort the dig after it.
        click();
        close();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        tick();
        drop();
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick();
        assertEquals(0, failures());
        assertEquals(2, checks.judgedOrderTicks());
    }

    @Test
    void inventoryOpenedAfterTheTicksClicksFails() {
        attack();
        open();
        tick();
        ctx.clientSwing(t);
        open();
        tick();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        open();
        tick();
        drop();
        open();
        tick();
        close();
        open();
        tick();
        assertEquals(5, failures());
    }

    @Test
    void dropAfterTheTicksClicksFails() {
        attack();
        drop();
        tick();
        ctx.clientBlockPlace(t, 1);
        drop();
        tick();
        click();
        drop();
        tick();
        assertEquals(3, failures());
    }

    @Test
    void windowInputInTheTickTheInventoryOpenedFails() {
        open();
        click();
        tick();
        open();
        close();
        tick();
        assertEquals(2, failures());
        assertEquals(2, checks.judgedOrderTicks());
    }

    @Test
    void spectatorIsNotJudged() {
        ctx.serverGameMode(t, 3);
        attack();
        open();
        tick();
        assertEquals(0, failures());
        assertEquals(0, checks.judgedOrderTicks());
    }

    private void click(int slot, int mode) {
        ctx.clientWindowClick(t, 0, slot, 0, mode);
    }

    @Test
    void clicksOfOneShiftStatePassE() {
        // Two shift-clicks and, still with shift down, a held stack dropped outside the window (mode 0, slot -999).
        click(9, 1);
        click(-999, 0);
        click(10, 1);
        tick();
        // Pickup, put down, double click: shift up.
        click(9, 0);
        click(10, 0);
        click(10, 6);
        tick();
        // Shift pressed between two ticks; single clicks are not judged.
        click(9, 0);
        tick();
        click(9, 1);
        tick();
        assertEquals(0, checks.failures(CheckType.PACKETORDER_E));
        assertEquals(2, checks.judgedClickTicks());
    }

    @Test
    void pickupAndShiftClickInOneTickFailE() {
        for (int i = 0; i < 2; i++) {
            click(9, 0);
            click(36, 1);
            tick();
        }
        assertEquals(2, checks.failures(CheckType.PACKETORDER_E));
        assertEquals(1, checks.violations(CheckType.PACKETORDER_E));
        assertEquals(CheckType.PACKETORDER_E, raised.get(1).check);
        click(9, 1);
        click(10, 6);
        tick();
        assertEquals(3, checks.failures(CheckType.PACKETORDER_E));
    }

    @Test
    void creativeIsNotJudgedByE() {
        ctx.serverGameMode(t, 1);
        click(9, 0);
        click(36, 1);
        tick();
        assertEquals(0, checks.judgedClickTicks());
    }
}
