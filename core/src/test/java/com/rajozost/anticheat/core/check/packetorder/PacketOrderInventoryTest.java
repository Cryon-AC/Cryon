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

/** PacketOrderD: the inventory key, the drop key, window input and the clicks in runTick's order. */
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
}
