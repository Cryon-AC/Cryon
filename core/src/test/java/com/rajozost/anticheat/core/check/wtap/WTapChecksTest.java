package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WTapA on hand-written sprint resets after hits. */
class WTapChecksTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final WTapChecks checks = new WTapChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    WTapChecksTest() {
        ctx.addFlagListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            tick();
        }
    }

    /** A sprinting hit, {@code delay} ticks to the stop, {@code gap} ticks to the start, then 5 quiet ticks. */
    private void reset(int delay, int gap) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        ticks(delay);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
        tick();
        ticks(gap - 1);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
        ticks(5);
    }

    @Test
    void humanResetsPass() {
        int[][] pattern = {{2, 1}, {0, 3}, {4, 2}, {1, 1}, {7, 2}, {0, 1}, {3, 4}, {1, 2}, {5, 1}, {0, 2}};
        for (int round = 0; round < 5; round++) {
            for (int[] p : pattern) {
                reset(p[0], p[1]);
            }
        }
        assertEquals(50, checks.judged());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void moduleResetsFail() {
        for (int i = 0; i < 10; i++) {
            reset(i % 2, 1);
        }
        // The 7th fast reset fails, then every one after it.
        assertEquals(4, checks.failures());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void resetWithoutSprintingHitIsNotJudged() {
        for (int i = 0; i < 10; i++) {
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            tick();
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
        }
        assertEquals(0, checks.judged());
    }
}
