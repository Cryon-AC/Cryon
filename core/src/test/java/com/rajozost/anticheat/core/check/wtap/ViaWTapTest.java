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

/** WTapA, D and E for 1.9+ clients: ticks they may have skipped, the release's double tap and item use. */
class ViaWTapTest {

    private static final int TARGET = 7;
    private static final long TICK = 50_000_000L;

    /** One client on hand-written ticks 50 ms apart. */
    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final WTapChecks checks = new WTapChecks(CheckConfig::defaults, raised::add);
        private long t = TICK;
        private short nextId = -1;
        /** Added to the next tick's length. */
        long late;
        double y = 64.0D;
        boolean ground = true;

        Client(int protocol) {
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            ctx.clientVersion(1, protocol);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            for (int i = 0; i < 30; i++) {
                tick();
            }
            ctx.clientEntityAction(t, ConnectionEvents.ACTION_START_SPRINTING);
            ticks(25);
        }

        void tick() {
            short id = nextId--;
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t, 0, id, true);
            t += TICK + late;
            late = 0;
            ctx.clientFlying(t, true, 0.5, y, 0.5, true, 0F, 0F, ground);
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) {
                tick();
            }
        }

        void hit() {
            ctx.clientAttack(t, TARGET);
            ctx.clientSwing(t);
        }

        void stop() {
            ctx.clientEntityAction(t, ConnectionEvents.ACTION_STOP_SPRINTING);
        }

        void start() {
            ctx.clientEntityAction(t, ConnectionEvents.ACTION_START_SPRINTING);
        }

        /** A sprinting hit, {@code delay} ticks to the stop, {@code gap} to the start; the span after the hit is late. */
        void reset(int delay, int gap, long lateNanos) {
            hit();
            late = lateNanos;
            ticks(delay);
            stop();
            tick();
            ticks(gap - 1);
            start();
            tick();
            ticks(25);
        }

        long failures(CheckType check) {
            return checks.failures(check);
        }
    }

    @Test
    void moduleFailsAOnEveryRelease() {
        for (int protocol : new int[]{47, 107, 393, 498, 758, 767, 774}) {
            Client c = new Client(protocol);
            for (int i = 0; i < 20; i++) {
                c.reset(0, 1, 0L);
            }
            assertEquals(0, c.checks.unsureResets(), protocol + "");
            // From the 12th fast one on.
            assertEquals(9, c.failures(CheckType.WTAP_A), protocol + ": " + c.raised);
        }
    }

    @Test
    void aTickThatMayBeSkippedLeavesTheResetOut() {
        // The flying packet that closes the hit's span comes 100 ms after the last: a 1.21.1 client may have run a tick
        // in between without one, so the stop may be a tick after the hit. A 1.8 client sent every tick.
        Client modern = new Client(767);
        Client old = new Client(47);
        for (int i = 0; i < 20; i++) {
            modern.reset(0, 1, TICK);
            old.reset(0, 1, TICK);
        }
        assertEquals(0, modern.checks.judged());
        assertEquals(0, modern.checks.lockJudged());
        assertTrue(modern.checks.unsureResets() >= 20);
        assertEquals(0, modern.raised.size(), modern.raised.toString());
        assertEquals(9, old.failures(CheckType.WTAP_A));
    }

    @Test
    void aSlowResetIsSlowByItsFlyingPacketsAlone() {
        // A stop 2 ticks after the hit is no fast reset however many ticks were skipped; its delay may be 2 or 3.
        Client c = new Client(767);
        for (int i = 0; i < 60; i++) {
            c.reset(2, 2, i % 2 == 0 ? 0L : TICK);
        }
        assertEquals(60, c.checks.judged());
        assertEquals(60, c.checks.lockJudged());
        // Only the 30 of known length count to the run, and the open ones do not end it.
        assertEquals(30, c.checks.bestDelayRun());
        Client other = new Client(767);
        for (int i = 0; i < 60; i++) {
            other.reset(i % 2 == 0 ? 2 : 4, 2, i % 2 == 0 ? 0L : TICK);
        }
        assertEquals(1, other.checks.bestDelayRun(), "4 or 5 ends a run of 2");
        assertEquals(0, c.raised.size() + other.raised.size());
    }

    /** Double tap starts of 20 resets with the stop in the hit tick and the start 5 ticks later. */
    private static long doubleTaps(int protocol, boolean air, boolean sneak) {
        Client c = new Client(protocol);
        for (int i = 0; i < 20; i++) {
            c.hit();
            c.stop();
            if (sneak) {
                c.ctx.clientEntityAction(c.t, ConnectionEvents.ACTION_START_SNEAKING);
            }
            c.y = air ? 65.0D : 64.0D;
            c.ground = !air;
            c.ticks(5);
            c.start();
            if (sneak) {
                c.ctx.clientEntityAction(c.t, ConnectionEvents.ACTION_STOP_SNEAKING);
            }
            c.y = 64.0D;
            c.ground = true;
            c.ticks(25);
        }
        assertEquals(20, c.checks.lockJudged());
        return c.checks.doubleTapStarts();
    }

    @Test
    void theDoubleTapFollowsTheRelease() {
        for (int protocol : new int[]{47, 340, 393, 769, 774}) {
            assertEquals(20, doubleTaps(protocol, false, false), protocol + " on the ground");
        }
        // Off the ground: under water from 1.13, anywhere in 1.21.11.
        assertEquals(0, doubleTaps(47, true, false));
        assertEquals(0, doubleTaps(340, true, false));
        assertEquals(20, doubleTaps(393, true, false));
        assertEquals(20, doubleTaps(774, true, false));
        // With the sneak key: 1.21.11 only.
        assertEquals(0, doubleTaps(47, false, true));
        assertEquals(0, doubleTaps(769, false, true));
        assertEquals(20, doubleTaps(774, false, true));
    }

    @Test
    void anItemUseAfterTheHitTickStopsTheSprintOnlyUpTo113() {
        for (int protocol : new int[]{47, 404, 498, 774}) {
            Client c = new Client(protocol);
            for (int i = 0; i < 10; i++) {
                c.hit();
                c.tick();
                c.ctx.clientBlockPlace(c.t, 255);
                c.stop();
                c.tick();
                c.ctx.clientDigging(c.t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                c.start();
                c.ticks(25);
                // In the hit's own tick the use keeps the sprint from coming back, on every release.
                c.hit();
                c.ctx.clientBlockPlace(c.t, 255);
                c.stop();
                c.tick();
                c.ctx.clientDigging(c.t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                c.start();
                c.ticks(25);
            }
            assertEquals(protocol >= 477 ? 10 : 0, c.checks.judged(), protocol + "");
            assertEquals(protocol >= 477 ? 10 : 20, c.checks.itemResets(), protocol + "");
        }
    }
}
