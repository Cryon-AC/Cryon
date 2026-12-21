package com.rajozost.anticheat.core.check.fasteat;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** FastEatA on a simulated client that eats normally, then with a packet burst. */
class FastEatChecksTest {

    private final TimerBurstHarness h = new TimerBurstHarness();
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig config = CheckConfig.defaults();
    private final FastEatChecks checks = new FastEatChecks(() -> config, raised::add, h.timer);

    FastEatChecksTest() {
        h.ctx.addItemUseListener(checks);
        h.ctx.addTickListener(checks);
    }

    private void eat(int burst) {
        h.ctx.traceItemUse(h.now(), ConnectionEvents.USE_CONSUME);
        h.ctx.clientBlockPlace(h.now(), ConnectionEvents.PLACE_FACE_USE_ITEM);
        h.tick();
        h.burst(burst);
        for (int i = 0; i < 32 - burst; i++) {
            h.tick();
        }
        // The server finished: S2F replaces the stack in hand (window 0, hotbar slot 36).
        h.ctx.serverSetSlot(h.now(), 0, 36);
        for (int i = 0; i < 20; i++) {
            h.tick();
        }
    }

    @Test
    void normalEatingPasses() {
        for (int i = 0; i < 5; i++) {
            eat(0);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(5, checks.judged());
    }

    @Test
    void burstWhileEatingFails() {
        eat(25);
        eat(25);
        assertEquals(2, raised.size(), raised.toString());
        assertTrue(raised.get(1).confirmed);
    }

    /** Stops at the first excess tick, proving the exact default boundary rather than a large burst. */
    private void oneExcessTick() {
        h.tick();
        for (int i = 0; i < 100; i++) {
            h.burst(1);
            if (h.timer.excessThisTick()) {
                return;
            }
        }
        throw new AssertionError("Expected an excess tick from the harness");
    }

    @Test
    void firstExcessTickFailsButNormalUseDecays() {
        checks.onItemUse(h.ctx, ConnectionEvents.USE_CONSUME);
        oneExcessTick();
        checks.onItemUseEnd(h.ctx, true);
        assertEquals(1, checks.judged());
        assertEquals(1, checks.failures());
        assertEquals(2.0D, checks.buffer(), 1e-12);
        assertEquals(0, checks.violations());
        for (int i = 0; i < 80; i++) {
            h.tick();
        }
        assertEquals(2.0D, checks.buffer(), 1e-12, "Idle ticks do not decay the check");
        eat(0);
        assertEquals(2, checks.judged());
        assertEquals(1, checks.failures());
        assertEquals(1.5D, checks.buffer(), 1e-12);
    }

    @Test
    void clientCancellationAndNonConsumeUsesAreNotJudged() {
        checks.onItemUse(h.ctx, ConnectionEvents.USE_CONSUME);
        oneExcessTick();
        checks.onItemUseEnd(h.ctx, false);
        checks.onItemUseEnd(h.ctx, true); // duplicate end cannot finish the cancelled use
        for (int kind : new int[]{ConnectionEvents.USE_NONE, ConnectionEvents.USE_UNKNOWN,
                ConnectionEvents.USE_BLOCK, ConnectionEvents.USE_BOW}) {
            checks.onItemUse(h.ctx, kind);
            h.burst(1);
            checks.onItemUseEnd(h.ctx, true);
        }
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void unclearUseIsJudgedAndDisabledCheckIsNot() {
        checks.onItemUse(h.ctx, ConnectionEvents.USE_UNCLEAR);
        oneExcessTick();
        checks.onItemUseEnd(h.ctx, true);
        assertEquals(1, checks.failures());
        config = config.with(CheckType.FASTEAT_A, config.get(CheckType.FASTEAT_A).withEnabled(false));
        checks.onItemUse(h.ctx, ConnectionEvents.USE_CONSUME);
        h.burst(25);
        checks.onItemUseEnd(h.ctx, true);
        assertEquals(1, checks.judged());
        assertEquals(1, raised.size());
    }

}
