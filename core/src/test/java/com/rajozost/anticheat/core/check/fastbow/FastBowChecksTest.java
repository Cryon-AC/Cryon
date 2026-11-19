package com.rajozost.anticheat.core.check.fastbow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.fasteat.TimerBurstHarness;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** FastBowA on a simulated client that draws normally, then with a packet burst. */
class FastBowChecksTest {

    private final TimerBurstHarness h = new TimerBurstHarness();
    private final List<Violation> raised = new ArrayList<>();
    private final FastBowChecks checks = new FastBowChecks(CheckConfig::defaults, raised::add, h.timer);

    FastBowChecksTest() {
        h.ctx.addItemUseListener(checks);
        h.ctx.addTickListener(checks);
        h.ctx.addFlagListener(checks);
    }

    private void shoot(int drawTicks, int burst) {
        h.ctx.traceItemUse(h.now(), ConnectionEvents.USE_BOW);
        h.ctx.clientBlockPlace(h.now(), ConnectionEvents.PLACE_FACE_USE_ITEM);
        h.tick();
        h.burst(burst);
        for (int i = 0; i < drawTicks; i++) {
            h.tick();
        }
        h.ctx.clientDigging(h.now(), ConnectionEvents.DIG_RELEASE_USE_ITEM);
        for (int i = 0; i < 20; i++) {
            h.tick();
        }
    }

    @Test
    void normalShotsPass() {
        shoot(20, 0);
        shoot(3, 0);
        shoot(40, 0);
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(3, checks.judged());
    }

    @Test
    void burstDrawFails() {
        shoot(0, 20);
        shoot(0, 20);
        assertEquals(2, raised.size(), raised.toString());
        assertTrue(raised.get(1).confirmed);
    }
}
