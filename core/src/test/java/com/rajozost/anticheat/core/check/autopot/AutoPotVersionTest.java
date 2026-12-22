package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** AutoPotA-C for clients that skip idle ticks (1.9-1.21.1): spans that may hold several ticks. */
class AutoPotVersionTest {

    private static final long MS = 1_000_000L;
    private static final int USE_ITEM_FACE = 255;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoPotChecks checks = new AutoPotChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private float yaw;
    private float pitch = 10F;
    private short txId;
    private float health = 20.0F;

    private void join(int protocol) {
        ctx.addFlagListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.addHealthListener(checks);
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.serverHealth(0, 20.0F, 20);
        ctx.serverGameMode(0, 0);
        ctx.serverTransaction(0, 0, --txId, false);
        ctx.clientTransaction(0, 0, txId, true);
        regular();
    }

    /** A second of turning ticks a tick apart: the spans after it are proven one tick. */
    private void regular() {
        for (int i = 0; i < SkippedTicks.WINDOW + 1; i++) {
            yaw += 1F;
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private void use() {
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
    }

    private long failures(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void nextTicksSlotInALongerSpanIsNotJudgedA() {
        join(340);
        use();
        // The use's tick moved nothing and sent no flying packet; the next tick's slot change shares the span.
        t += 50 * MS;
        ctx.clientHeldItemChange(t, 3);
        yaw += 1F;
        tick();
        assertEquals(0, failures(CheckType.AUTOPOT_A));
        regular();
        use();
        ctx.clientHeldItemChange(t, 0);
        yaw += 1F;
        tick();
        assertEquals(1, failures(CheckType.AUTOPOT_A));
    }

    @Test
    void flickBackOverALongerSpanIsNotJudgedB() {
        join(340);
        float before = yaw;
        pitch = 80F;
        tick(); // flicked down
        use();
        // Held for a tick without a packet, then back.
        t += 50 * MS;
        pitch = 10F;
        yaw = before;
        tick();
        assertEquals(0, failures(CheckType.AUTOPOT_B));
        regular();
        before = yaw;
        pitch = 80F;
        tick();
        use();
        pitch = 10F;
        yaw = before;
        tick();
        assertEquals(1, failures(CheckType.AUTOPOT_B));
    }

    private void hit() {
        ctx.serverTransaction(t, 0, --txId, false);
        health -= 1.0F;
        ctx.serverHealth(t, health, 20);
        ctx.serverTransaction(t, 0, (short) (txId - 1), false);
        ctx.clientTransaction(t, 0, txId, true);
        txId--;
        ctx.clientTransaction(t, 0, txId, true);
    }

    private void heal() {
        ctx.traceUsedItem(t, 373, 16421);
        ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
        use();
    }

    @Test
    void healAfterSkippedTicksIsNoReflexC() {
        join(340);
        hit();
        tick();
        // 200 ms without a flying packet, then the heal: up to five ticks after the drop, not two.
        t += 150 * MS;
        yaw += 1F;
        tick();
        heal();
        assertEquals(1, checks.heals());
        assertEquals(0, checks.reflexHeals());
    }

    @Test
    void oneEightCountsItsPacketsC() {
        join(47);
        hit();
        tick();
        t += 150 * MS;
        yaw += 1F;
        tick();
        heal();
        assertEquals(1, checks.reflexHeals());
    }
}
