package com.rajozost.anticheat.core.check.wtap;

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
        transaction();
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
    }

    private short nextId = -1;

    /** An own transaction written and answered at once. */
    private void transaction() {
        short id = nextId--;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t++, 0, id, true);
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
    void blockhitResetsAreNotJudged() {
        // Hit, block in the same or the next tick (the 0.2 input stops the sprint), release the tick after: START.
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            ticks(i % 2);
            ctx.clientBlockPlace(t++, 255);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            tick();
            ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
            ticks(3);
        }
        assertEquals(0, checks.judged());
        assertEquals(20, checks.itemResets());
        assertEquals(0, checks.failures(), raised.toString());
        // W-tap resets afterwards are judged again.
        for (int i = 0; i < 10; i++) {
            reset(i % 2, 1);
        }
        assertEquals(4, checks.failures());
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

    @Test
    void alternatingSprintPasses() {
        for (int i = 0; i < 100; i++) {
            ctx.clientEntityAction(t++, i % 2 == 0 ? ConnectionEvents.ACTION_STOP_SPRINTING
                    : ConnectionEvents.ACTION_START_SPRINTING);
            ticks(1 + i % 3);
        }
        assertEquals(100, checks.judgedActions());
        assertEquals(0, checks.noStopFailures(), raised.toString());
    }

    @Test
    void noStopRestartAfterEveryHitFails() {
        for (int i = 0; i < 5; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            ticks(3);
        }
        assertEquals(5, checks.noStopFailures());
        assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.WTAP_B), raised.toString());
    }

    @Test
    void newEntityForgetsTheLastActionUntilTheClientAnswers() {
        // START was the last action; the respawn gives a new entity whose first sprint is a START again.
        ctx.serverRespawn(t++);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING); // old or new entity: unclear
        tick();
        transaction();
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING); // first one known: not judged
        tick();
        assertEquals(0, checks.noStopFailures(), raised.toString());
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
        assertEquals(1, checks.noStopFailures());
    }
}
