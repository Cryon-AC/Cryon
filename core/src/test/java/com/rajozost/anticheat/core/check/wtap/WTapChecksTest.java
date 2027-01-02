package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WTapA, B, D, E and F on hand-written sprint resets after hits. */
class WTapChecksTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final WTapChecks checks = new WTapChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    WTapChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        // The target is a player the client was sent (WTapD/E judge only hits on players).
        ctx.serverSpawnPlayer(t++, TARGET, 80, 64 * 32, 16);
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

    /** A tick: the server's transaction of the tick, answered at once, then the flying packet. */
    private void tick() {
        transaction();
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            tick();
        }
    }

    private long d() {
        return checks.failures(CheckType.WTAP_D);
    }

    private long e() {
        return checks.failures(CheckType.WTAP_E);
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
        for (int i = 0; i < 20; i++) {
            reset(0, 1);
        }
        // The first start may be the echo of the start before the fight (guessed: this stream reports no echoes, and no
        // reset has proven the sprint key yet). The 12th fast reset of 16 fails, then every one after it.
        assertEquals(1, checks.echoExcused());
        assertEquals(8, checks.failures(), raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void resetsTheTickAfterTheHitAreNotFast() {
        // W let go the tick after the click and up one tick: a hand does that as often as in the click tick or more,
        // A sprint reset module never does (every fast reset of its traces stops in the hit tick).
        for (int i = 0; i < 40; i++) {
            reset(1, 1);
        }
        for (int i = 0; i < 40; i++) {
            reset(i % 2, 1);
        }
        assertEquals(80, checks.judged());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void rhythmicHandOverALongSessionPassesA() {
        // 1,000 resets (about 20 minutes of fighting) of the most hit-locked hand: 27 % of its resets let go of W in the
        // click tick (the highest bundled trace), held 1-4 ticks as the corpus hands (half of them one tick), each reset
        // repeating the last delay and hold with chance 0.2 (above the most regular hand measured, 0.15). About 13.5 %
        // of its resets are fast and they come in runs; 6 of 10 fast failed such sessions most of the time.
        Random r = new Random(7);
        int delay = 2;
        int hold = 1;
        for (int i = 0; i < 1000; i++) {
            if (i == 0 || r.nextDouble() >= 0.2) {
                delay = r.nextDouble() < 0.27 ? 0 : 1 + r.nextInt(7);
                double u = r.nextDouble();
                hold = u < 0.5 ? 1 : u < 0.8 ? 2 : u < 0.95 ? 3 : 4;
            }
            reset(delay, hold);
        }
        assertEquals(1000, checks.judged());
        assertEquals(0, checks.failures(), raised.toString());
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
        for (int i = 0; i < 16; i++) {
            reset(0, 1);
        }
        assertEquals(5, checks.failures());
    }

    @Test
    void itemUsesThatDidNotStopTheSprintAreNoExcuse() {
        // A block right after the start's tick began, and a rod in the tick of the stop: neither slowed the stop's tick.
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            if (i % 2 == 0) {
                ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
                ctx.clientBlockPlace(t++, 255);
            }
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            tick();
            if (i % 2 == 1) {
                ctx.clientBlockPlace(t++, 255);
                ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            }
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
            ticks(5);
        }
        assertEquals(0, checks.itemResets());
        assertEquals(8, checks.failures(), raised.toString());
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

    @Test
    void sprintThroughAWorldChangeStartsAgain() {
        // START was the last action; nothing is sent while the S07 is in flight, then the new entity starts sprinting.
        ctx.serverRespawn(t++);
        ticks(3);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
        assertEquals(0, checks.noStopFailures(), raised.toString());
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        tick();
        assertEquals(1, checks.noStopFailures());
    }

    // ---- WTapD ------------------------------------------------------------------------------------------------------

    @Test
    void lockedModuleWithRandomHoldFails() {
        // A sprint reset module: stop in the hit tick, start 1-3 ticks later. A double tap cannot start the sprint by
        // tick 3 without letting go of W in the hit tick, so all of them are locked.
        Random r = new Random(1);
        for (int i = 0; i < 30; i++) {
            reset(0, 1 + r.nextInt(3));
        }
        assertEquals(30, checks.lockJudged());
        assertEquals(0, checks.doubleTapStarts());
        // The first start may be the echo of the start before the fight (guessed: this stream reports no echoes).
        assertTrue(checks.bestLocked() >= 19, "best " + checks.bestLocked());
        // From the 18th locked reset on, every one.
        assertTrue(d() >= 11, raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.WTAP_D), raised.toString());
    }

    @Test
    void rhythmicHandOverALongSessionPassesD() {
        // A long session (1,000 resets, about 20 minutes of fighting) of the most hit-locked legit hand: 27 % of its
        // resets let go of W in the click tick (8 of 30, the highest bundled trace), each reset repeating the last one's
        // delay and hold with chance 0.15 (the most regular legit hand; the corpus hands together measure 0). The
        // windows overlap and the hand's rhythm runs through them, so the margin must hold for the whole session.
        Random r = new Random(5);
        int delay = 2;
        int hold = 1;
        for (int i = 0; i < 1000; i++) {
            if (i == 0 || r.nextDouble() >= 0.15) {
                delay = r.nextDouble() < 0.27 ? 0 : 1 + r.nextInt(6);
                hold = 1 + r.nextInt(3);
            }
            reset(delay, hold);
        }
        assertEquals(1000, checks.lockJudged());
        assertTrue(checks.bestLocked() < 18, "best " + checks.bestLocked());
        assertEquals(0, d(), raised.toString());
        assertEquals(0, e(), raised.toString());
    }

    @Test
    void handResetsPassD() {
        // A key holder W-tapping 0-6 ticks after its clicks, a quarter of them in the hit tick itself.
        int[][] pattern = {{2, 1}, {0, 1}, {4, 2}, {1, 1}, {3, 2}, {0, 2}, {5, 1}, {1, 3}, {2, 2}, {6, 1},
                {0, 1}, {3, 1}, {1, 2}, {2, 1}, {0, 3}, {4, 1}, {1, 1}, {2, 3}, {3, 1}, {0, 2}};
        for (int round = 0; round < 5; round++) {
            for (int[] p : pattern) {
                reset(p[0], p[1]);
            }
        }
        assertEquals(100, checks.lockJudged());
        assertEquals(5, checks.bestLocked());
        assertEquals(0, d(), raised.toString());
        assertEquals(0, e(), raised.toString());
    }

    @Test
    void doubleTapSprinterPasses() {
        // No sprint key: every sprinting hit on a player stops the sprint in its tick, the double tap starts it again
        // 4-8 ticks later (first release after the hit tick, both presses within the toggle timer, on the ground).
        Random r = new Random(2);
        for (int i = 0; i < 60; i++) {
            reset(0, 4 + r.nextInt(5));
        }
        assertEquals(60, checks.doubleTapStarts());
        assertEquals(0, checks.bestLocked());
        assertEquals(0, d(), raised.toString());
    }

    @Test
    void doubleTapInTheAirIsNoExcuse() {
        // onLivingUpdate starts a double-tap sprint only on the ground: a start 4+ ticks after the stop, all in the air,
        // needed the sprint key, so its stop in the hit tick was W let go in that tick.
        Random r = new Random(3);
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            airTicks(4 + r.nextInt(3));
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
            ticks(5);
        }
        assertEquals(0, checks.doubleTapStarts());
        // Locked 18, 19 and 20 of 20.
        assertEquals(3, d(), raised.toString());
    }

    private void airTicks(int n) {
        for (int i = 0; i < n; i++) {
            transaction();
            ctx.clientFlying(t++, true, 0.5, 65, 0.5, true, 0F, 0F, false);
        }
    }

    @Test
    void startFromTheServersEchoIsNotLocked() {
        // High ping, no sprint key: the client hits right after starting, the hit stops it, and the server's echo of
        // the start (S1C, sprint bit on) turns the sprint back on when it arrives: START with no key, 2 ticks later.
        for (int i = 0; i < 30; i++) {
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            short id = nextId--;
            ctx.serverSelfFlags(t++, 8);
            ctx.serverTransaction(t++, 0, id, false);
            flyingOnly();
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            flyingOnly();
            ctx.clientTransaction(t++, 0, id, true);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            flyingOnly();
            // The server's echo of that start, then the hit's stop echo stops it again (no key, W held).
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            ticks(8);
        }
        assertEquals(30, checks.lockJudged());
        assertEquals(30, checks.echoStarts());
        assertEquals(0, d(), raised.toString());
        // WTapA: every reset stops in the hit tick and starts the next, but nothing proves a sprint key.
        assertEquals(30, checks.echoExcused());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void echoExcusesNothingOnceTheSprintKeyIsProven() {
        // A stop 2 ticks after a sprinting hit on a player: this client holds the sprint key (without it the hit stops
        // the sprint in its own tick), so for the next 20 resets a start the tick after a stop needed W pressed again.
        reset(2, 2);
        for (int i = 0; i < 40; i++) {
            echoStartedReset();
        }
        assertEquals(41, checks.lockJudged());
        // Resets 2-20 are fast whatever the echo did; from the 21st on the echo excuses them again.
        assertEquals(21, checks.echoExcused());
        // The 12th to 19th fast reset fail (12 of 16 and more).
        assertEquals(8, checks.failures(), raised.toString());
    }

    /** A sprinting hit, the stop in its tick and a start the next tick, with the server's echo of the last start. */
    private void echoStartedReset() {
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
        ticks(3);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        short id = nextId--;
        ctx.serverSelfFlags(t++, 8);
        ctx.serverTransaction(t++, 0, id, false);
        flyingOnly();
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
        flyingOnly();
        ctx.clientTransaction(t++, 0, id, true);
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
        flyingOnly();
        ticks(3);
    }

    /** A tick whose server transaction is still on its way (no answer in it). */
    private void flyingOnly() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
    }

    @Test
    void startWithoutTheEchoIsLocked() {
        // The same stream without the server's echo before the transaction: the start needed the sprint key.
        for (int i = 0; i < 30; i++) {
            ctx.serverSelfFlags(t++, 0);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            short id = nextId--;
            ctx.serverTransaction(t++, 0, id, false);
            flyingOnly();
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            flyingOnly();
            ctx.clientTransaction(t++, 0, id, true);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            flyingOnly();
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            ticks(8);
        }
        assertEquals(0, checks.echoStarts());
        assertTrue(d() > 0, raised.toString());
        assertEquals(0, checks.echoExcused());
        assertTrue(checks.failures() > 0, raised.toString());
    }

    @Test
    void mobHitsAreNotJudgedByD() {
        // A mob's attackEntityFrom returns false on the client: no forced stop, and no hit on a player.
        for (int i = 0; i < 30; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, 4242);
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            tick();
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
            ticks(5);
        }
        assertEquals(0, checks.lockJudged());
        // WTapA judges them; the first start may be the guessed echo of the start before (no sprint key proven).
        assertEquals(1, checks.echoExcused());
        assertEquals(29, checks.judged());
    }

    // ---- WTapE ------------------------------------------------------------------------------------------------------

    @Test
    void fixedDelayModuleFails() {
        // "Delay after attack" 3 ticks, hold 1-4: every stop 3 ticks after the hit.
        Random r = new Random(4);
        for (int i = 0; i < 60; i++) {
            reset(3, 1 + r.nextInt(4));
        }
        assertEquals(0, d());
        assertEquals(60, checks.bestDelayRun());
        // From the 40th reset in a row on, every one.
        assertEquals(21, e(), raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.WTAP_E), raised.toString());
    }

    @Test
    void steadyHandDelayPassesE() {
        // A practised hand: two of three stops 2 ticks after the click, the rest a tick either side.
        int[] delays = {2, 2, 1, 2, 3, 2, 2, 1, 2, 2, 3, 2, 2, 2, 1, 2, 3, 2, 2, 1};
        for (int round = 0; round < 5; round++) {
            for (int delay : delays) {
                reset(delay, 2);
            }
        }
        assertEquals(3, checks.bestDelayRun());
        assertEquals(0, e(), raised.toString());
    }

    @Test
    void mostRegularHandOverALongSessionPassesE() {
        // 1,000 resets of a hand that lets go of W 2 ticks after the click in 62 % of its resets (the upper bound for
        // the most regular legit hand, 19 of 41 at one delay) and repeats the last delay with chance 0.15: 18 of 20 at
        // one delay is common here, 40 in a row is not.
        Random r = new Random(6);
        int delay = 2;
        for (int i = 0; i < 1000; i++) {
            if (i == 0 || r.nextDouble() >= 0.15) {
                delay = r.nextDouble() < 0.62 ? 2 : r.nextBoolean() ? 1 : 3 + r.nextInt(3);
            }
            reset(delay, 1 + r.nextInt(3));
        }
        assertTrue(checks.bestDelayRun() < 40, "run " + checks.bestDelayRun());
        assertEquals(0, e(), raised.toString());
    }

    // ---- WTapF ------------------------------------------------------------------------------------------------------

    private long f() {
        return checks.failures(CheckType.WTAP_F);
    }

    @Test
    void boundedModuleFails() {
        // W let go 0-2 ticks after every hit for 1-2 ticks: neither locked nor at one delay.
        Random r = new Random(7);
        for (int i = 0; i < 90; i++) {
            reset(r.nextInt(3), 1 + r.nextInt(2));
        }
        assertEquals(0, d(), raised.toString());
        assertEquals(0, e(), raised.toString());
        // The first resets may be left out while nothing proves the sprint key; from the 80th judged one on, every one.
        assertTrue(checks.bestBounded() >= 87, "run " + checks.bestBounded());
        assertEquals(checks.bestBounded() - 79, f(), raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.WTAP_F), raised.toString());
    }

    @Test
    void oneResetOutsideTheBoundsStartsTheRunAgain() {
        for (int[] outside : new int[][]{{4, 1}, {1, 4}}) {
            for (int i = 0; i < 79; i++) {
                reset(1 + i % 3, 1 + i % 2);
            }
            reset(outside[0], outside[1]);
        }
        assertEquals(79, checks.bestBounded());
        assertEquals(0, f(), raised.toString());
    }

    @Test
    void mostRegularHandOverALongSessionPassesF() {
        // 62 % at one delay and a repeat now and then as above: 85 % of its resets are inside the bounds, over the
        // highest recorded hand (56 %).
        Random r = new Random(8);
        int delay = 2;
        for (int i = 0; i < 1000; i++) {
            if (i == 0 || r.nextDouble() >= 0.15) {
                delay = r.nextDouble() < 0.62 ? 2 : r.nextInt(8);
            }
            reset(delay, 1 + r.nextInt(3));
        }
        assertTrue(checks.bestBounded() < 80, "run " + checks.bestBounded());
        assertEquals(0, f(), raised.toString());
    }

    @Test
    void echoStartedResetsAreLeftOutOfF() {
        // No sprint key: the hit stops the sprint and the server's echo starts it, always 0 and 1 ticks.
        ctx.serverSelfFlags(t++, 0);
        for (int i = 0; i < 100; i++) {
            echoStartedReset();
        }
        assertEquals(0, f(), raised.toString());
        assertTrue(checks.bestBounded() <= 1, "run " + checks.bestBounded());
    }
}
