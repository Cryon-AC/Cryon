package com.rajozost.anticheat.core.check.fasteat;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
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
    private final FastEatChecks checks = new FastEatChecks(CheckConfig::defaults, raised::add, h.timer);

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
}
