package com.rajozost.anticheat.core.check.cheststealer;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ChestStealerA-C for clients that skip idle ticks (1.9-1.21.1): no tick is counted that may not have run. */
class ChestStealerVersionTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final ChestStealerChecks checks = new ChestStealerChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private short nextTransaction = -1;
    private int window = 1;
    private double x = 0.5;

    private void join(int protocol) {
        ctx.addWindowListener(checks);
        ctx.addTransactionListener(checks);
        ctx.addTickListener(checks);
        ctx.addPlaceListener(checks);
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        ctx.serverTransaction(t, 0, nextTransaction, false);
        ctx.clientTransaction(t + MS, 0, nextTransaction--, true);
        regular();
    }

    /** A second of moving ticks a tick apart: the spans after it are proven one tick. */
    private void regular() {
        for (int i = 0; i < SkippedTicks.WINDOW + 1; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, x += 0.1, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void openChest() {
        ctx.clientBlockPlace(t, 2);
        ctx.placeTarget(t, 0, 64, 2, 8, 8, 0);
        ctx.serverOpenWindow(t, window);
        ctx.serverTransaction(t, 0, nextTransaction, false);
    }

    private void answer(long at) {
        ctx.clientTransaction(at, 0, nextTransaction--, true);
    }

    private void shift(int slot) {
        ctx.clientWindowClick(t, window, slot, 0, 1);
    }

    private void close() {
        ctx.clientCloseWindow(t, window);
        window = window % 100 + 1;
    }

    private long failures(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void firstClickIsBoundedBySendTimeA() {
        join(340);
        // Standing at the chest: no flying packet. The answer came 60 ms after the S2D, the click 40 ms after that:
        // as a 1.8 client (no tick between) this would be a fast first click; the send time allows 99 ms.
        long sent = t;
        openChest();
        answer(sent + 60 * MS);
        t = sent + 100 * MS;
        shift(0);
        assertEquals(0, failures(CheckType.CHESTSTEALER_A));
        close();
        tick();
        regular();
        // 30 ms after the send, before the answer: at most 29 ms of reaction.
        sent = t;
        openChest();
        t = sent + 30 * MS;
        shift(0);
        answer(t + MS);
        assertEquals(1, failures(CheckType.CHESTSTEALER_A));
    }

    @Test
    void oneEightCountsTicksA() {
        join(47);
        long sent = t;
        openChest();
        answer(sent + 60 * MS);
        t = sent + 100 * MS;
        shift(0);
        assertEquals(1, failures(CheckType.CHESTSTEALER_A));
    }

    @Test
    void burstInASpanThatMayHoldSeveralTicksIsNotJudgedB() {
        join(340);
        openChest();
        answer(t + MS);
        tick();
        shift(0);
        tick();
        // 200 ms without a flying packet: four shift-clicks over up to four ticks.
        t += 150 * MS;
        for (int slot = 1; slot <= 4; slot++) {
            shift(slot);
        }
        tick();
        assertEquals(0, failures(CheckType.CHESTSTEALER_B));
        regular();
        for (int slot = 5; slot <= 8; slot++) {
            shift(slot);
        }
        tick();
        assertEquals(1, failures(CheckType.CHESTSTEALER_B));
    }

    @Test
    void rateWindowCoversNoMoreThanASecondC() {
        join(340);
        openChest();
        answer(t + MS);
        tick();
        // 15 new slots a second, in spans of 200 ms: never more than 15 in any second.
        int slot = 0;
        for (int span = 0; span < 20; span++) {
            for (int i = 0; i < 3; i++) {
                shift(slot++ % 27);
            }
            t += 150 * MS;
            tick();
        }
        assertEquals(0, failures(CheckType.CHESTSTEALER_C));
    }

    @Test
    void rateOfAClientThatSendsEveryTickC() {
        join(47);
        openChest();
        answer(t + MS);
        tick();
        int slot = 0;
        for (int span = 0; span < 20; span++) {
            for (int i = 0; i < 3; i++) {
                shift(slot++ % 27);
            }
            t += 150 * MS;
            tick();
        }
        assertTrue(failures(CheckType.CHESTSTEALER_C) > 0);
    }
}
