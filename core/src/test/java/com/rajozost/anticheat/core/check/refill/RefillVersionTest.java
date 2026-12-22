package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RefillA/B for 1.9-1.11.2, which still send the C16; ticks they may have run without a flying packet count. */
class RefillVersionTest {

    private static final long MS = 1_000_000L;
    private static final int OPEN_INVENTORY = 2;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final RefillChecks checks = new RefillChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    private void join(int protocol) {
        ctx.addWindowListener(checks);
        ctx.addTickListener(checks);
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 10F, true);
        t += 50 * MS;
    }

    private void click(int slot) {
        ctx.clientWindowClick(t, 0, slot, 0, 1);
    }

    private long failures(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void ownInventoryFromTwelveOpensWithoutAPacketA() {
        join(340); // 1.12.2: CPacketClientStatus.State has respawn and stats only
        ctx.clientCloseWindow(t, 0);
        tick();
        for (int i = 0; i < 4; i++) {
            click(10 + i);
            tick();
            ctx.clientCloseWindow(t, 0);
            tick();
        }
        assertEquals(0, failures(CheckType.REFILL_A));
    }

    @Test
    void elevenStillAnnouncesTheInventoryA() {
        join(316); // 1.11.2: processKeyBinds sends OPEN_INVENTORY_ACHIEVEMENT before GuiInventory
        ctx.clientCloseWindow(t, 0);
        tick();
        click(10);
        tick();
        assertEquals(1, failures(CheckType.REFILL_A));
    }

    @Test
    void aClickInTheNextTickFailsElevenB() {
        join(316);
        ctx.clientCloseWindow(t, 0);
        for (int i = 0; i < 25; i++) {
            tick();
        }
        for (int i = 0; i < 3; i++) {
            ctx.clientStatus(t - MS, OPEN_INVENTORY);
            tick();
            // The next tick's handleInput, before its flying packet.
            ctx.clientWindowClick(t - 2 * MS, 0, 10, 0, 1);
            ctx.clientCloseWindow(t - MS, 0);
            tick();
        }
        assertEquals(3, failures(CheckType.REFILL_B));
        assertEquals(0, failures(CheckType.REFILL_A));
    }

    @Test
    void aSpanThatMayHoldTicksIsNotJudgedB() {
        join(316); // skips idle ticks: no flying packet while standing still
        ctx.clientCloseWindow(t, 0);
        tick();
        for (int i = 0; i < 3; i++) {
            ctx.clientStatus(t, OPEN_INVENTORY);
            t += 80 * MS;
            click(10);
            ctx.clientCloseWindow(t, 0);
            tick();
        }
        assertEquals(0, failures(CheckType.REFILL_B));
        assertEquals(0, failures(CheckType.REFILL_A));
    }

    @Test
    void oneEightCountsItsTicksB() {
        join(47);
        ctx.clientCloseWindow(t, 0);
        tick();
        ctx.clientStatus(t, OPEN_INVENTORY);
        t += 80 * MS;
        click(10);
        assertTrue(failures(CheckType.REFILL_B) > 0);
    }
}
