package com.rajozost.anticheat.core.check.hitselect;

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

/** HitSelectA: the target stands 2 blocks east of the player for the whole fight; clicks come from a model clicker. */
class HitSelectChecksTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    HitSelectChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick(false);
        tick(false);
    }

    private void tick(boolean click) {
        if (click) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET);
        }
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90.0F, 0F, true);
    }

    /** A swing (and a C02 on {@code attackId} unless -1) in a tick that ends looking along {@code yaw}. */
    private void swingTick(int attackId, float yaw) {
        ctx.clientSwing(t++);
        if (attackId != -1) {
            ctx.clientAttack(t++, attackId);
        }
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    /** Next click interval of a clicker at about {@code cps}, 1-tick granularity. */
    private static int interval(Random r, double cps) {
        return Math.max(1, (int) Math.round(20.0D / cps + r.nextGaussian() * 0.8D));
    }

    /** HitSelect over a clicker: clicks inside the 9 ticks after a landed hit are cancelled whole (no swing). */
    private void cheat(Random r, double cps, int ticks) {
        cheat(r, cps, ticks, FAKE_NONE);
    }

    private static final int FAKE_NONE = 0;
    /** The module swings alone in tick 5 after each landed hit, looking at the target. */
    private static final int FAKE_SWING = 1;
    /** The module swings and attacks an id the server never spawned in tick 5. */
    private static final int FAKE_UNKNOWN_ID = 2;
    /** Not a module: a hand that swings into the span while looking away from the target (a miss). */
    private static final int MISS_LOOKING_AWAY = 3;

    private void cheat(Random r, double cps, int ticks, int fake) {
        int nextClick = 0;
        int sinceLanded = 100;
        for (int i = 0; i < ticks; i++) {
            sinceLanded++;
            boolean click = false;
            if (--nextClick <= 0) {
                nextClick = interval(r, cps);
                click = sinceLanded >= 10;
            }
            if (click) {
                sinceLanded = 0;
            }
            if (!click && sinceLanded == 5 && fake != FAKE_NONE) {
                swingTick(fake == FAKE_UNKNOWN_ID ? 4242 : -1, fake == MISS_LOOKING_AWAY ? 90.0F : -90.0F);
                continue;
            }
            tick(click);
        }
    }

    /**
     * Review 2026-12-20: one fake click per landed hit turned HitSelectA off for good. A swing alone while the target is
     * certainly under the crosshair, or an attack on an id the client was never sent, is no early click.
     */
    @Test
    void fakeClicksIntoTheSpanDoNotHideTheModule() {
        for (int fake : new int[]{FAKE_SWING, FAKE_UNKNOWN_ID}) {
            HitSelectChecksTest test = new HitSelectChecksTest();
            test.cheat(new Random(1), 12.0D, 1200, fake);
            assertTrue(test.checks.failures() >= 3, "fake " + fake + ": " + test.raised);
            assertTrue(test.raised.get(test.raised.size() - 1).confirmed, "fake " + fake);
        }
    }

    private long swingOnly() {
        return raised.stream().filter(v -> v.check == CheckType.HITSELECT_C && v.confirmed).count();
    }

    /** HitSelectC: the hits a module takes away while it keeps the swings. 1.9+: {@link ModernHitSelectTest}. */
    @Test
    void swingsWithoutTheirHitFail() {
        for (int protocol : new int[]{5, 47}) {
            HitSelectChecksTest test = new HitSelectChecksTest();
            test.ctx.clientVersion(test.t, protocol);
            test.cheat(new Random(1), 12.0D, 400, FAKE_SWING);
            assertTrue(test.swingOnly() > 0, protocol + ": " + test.raised);
        }
    }

    @Test
    void swingsBesideTheTargetAndHitsPass() {
        cheat(new Random(1), 12.0D, 1200, MISS_LOOKING_AWAY);
        assertEquals(0L, checks.cancelled(), raised.toString());
    }

    /** A target that dies or turns spectator is not in the mouse-over any more, whatever the server still sends of it. */
    @Test
    void swingsAtATargetThatIsNeverHitAgainPass() {
        for (int fight = 0; fight < 10; fight++) {
            cheat(new Random(fight), 12.0D, 100, FAKE_NONE);
            for (int i = 0; i < 60; i++) {
                swingTick(-1, -90.0F);
            }
        }
        assertEquals(0L, checks.cancelled(), raised.toString());
    }

    /**
     * A button held on a block in front of the target swings without a dig as often as the last break's
     * {@code blockHitDelay} is left, however long ago the break was: five times, and never a sixth.
     */
    @Test
    void swingsOfTheBlockHitDelayPass() {
        for (int swings : new int[]{5, 6}) {
            HitSelectChecksTest test = new HitSelectChecksTest();
            for (int fight = 0; fight < 10; fight++) {
                test.ctx.clientDigging(test.t++, ConnectionEvents.DIG_FINISH);
                for (int i = 0; i < 30; i++) {
                    test.tick(false);
                }
                test.tick(true);
                for (int i = 0; i < swings; i++) {
                    test.swingTick(-1, -90.0F);
                }
                test.tick(true);
            }
            assertEquals(swings == 5 ? 0L : 10L, test.checks.cancelled(), swings + ": " + test.raised);
        }
    }

    /** Digs in the way, and adventure mode, where a block in the way sends none. */
    @Test
    void swingsAtABlockInTheWayPass() {
        for (boolean adventure : new boolean[]{false, true}) {
            HitSelectChecksTest test = new HitSelectChecksTest();
            if (adventure) {
                test.ctx.serverGameMode(test.t++, 2);
            }
            for (int i = 0; i < 300; i++) {
                if (i % 10 == 5) {
                    test.ctx.clientSwing(test.t);
                    if (!adventure) {
                        test.ctx.clientDigging(test.t, ConnectionEvents.DIG_START);
                    }
                    test.tick(false);
                } else {
                    test.tick(i % 10 == 0);
                }
            }
            assertEquals(0L, test.checks.cancelled(), adventure + ": " + test.raised);
        }
    }

    @Test
    void aSwingThatMayMissIsAnEarlyClick() {
        cheat(new Random(1), 12.0D, 1200, MISS_LOOKING_AWAY);
        assertTrue(checks.samples() > 50);
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void hitSelectOverFastClickerFails() {
        cheat(new Random(1), 12.0D, 1200);
        assertTrue(checks.failures() >= 3, raised.toString());
        assertTrue(raised.get(raised.size() - 1).confirmed);
    }

    @Test
    void hitSelectOverHandClickingFails() {
        // A hand at 8 CPS under the module: the first click after the span comes in tick 10-12 nearly always.
        cheat(new Random(2), 8.0D, 1600);
        assertTrue(checks.violations() > 0, raised.toString());
    }

    @Test
    void spamClickerPasses() {
        Random r = new Random(3);
        int next = 0;
        for (int i = 0; i < 2000; i++) {
            boolean click = --next <= 0;
            if (click) {
                next = interval(r, 9.0D);
            }
            tick(click);
        }
        assertTrue(checks.samples() > 50);
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void deliberateHumanTimingPasses() {
        // A human waiting for each knockback on purpose: next hit 10 +- 1.5 ticks after the last, sometimes early.
        Random r = new Random(4);
        for (int s = 0; s < 400; s++) {
            int gap = Math.max(7, (int) Math.round(10.8D + r.nextGaussian() * 1.5D));
            tick(true);
            for (int i = 1; i < gap; i++) {
                tick(false);
            }
        }
        assertTrue(checks.samples() > 200);
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void targetOutOfReachIsNotJudged() {
        ctx.serverEntityTeleport(t++, TARGET, 8 * 32, 64 * 32, 16, true);
        ctx.serverTransaction(t++, 0, (short) -2, false);
        ctx.clientTransaction(t++, 0, (short) -2, true);
        for (int i = 0; i < 20; i++) {
            tick(false);
        }
        cheat(new Random(5), 12.0D, 1200);
        assertEquals(0, checks.samples());
    }

    private short tx = -10;

    /** Silent for {@code wait} ticks next to the target, hit (S12 + transaction answered), click after {@code react}. */
    private void engagement(int wait, int react) {
        for (int i = 0; i < wait; i++) {
            tick(false);
        }
        ctx.serverTransaction(t++, 0, tx, false);
        ctx.serverEntityVelocity(t++, 1, 0, 3000, 2000);
        ctx.serverTransaction(t++, 0, (short) (tx - 1), false);
        ctx.clientTransaction(t++, 0, tx, true);
        ctx.clientTransaction(t++, 0, (short) (tx - 1), true);
        tx -= 2;
        for (int i = 0; i < react; i++) {
            tick(false);
        }
        // Fight: 30 ticks of clicking, then the players part (no clicks counted as silence: out of reach is modelled by
        // clicking, which resets the silence).
        for (int i = 0; i < 30; i++) {
            tick(i % 2 == 0);
        }
    }

    @Test
    void waitForFirstHitFails() {
        Random r = new Random(6);
        for (int i = 0; i < 9; i++) {
            engagement(12 + r.nextInt(30), i % 2);
        }
        assertEquals(9, checks.engagements());
        assertTrue(checks.violations(CheckType.HITSELECT_B) > 0, checks.mostEvidence() + " " + raised);
    }

    /** A rod, a snowball or a stick is not kept in use: only the click itself ends the silence, not all that follow. */
    @Test
    void aThrownItemDoesNotEndTheJudging() {
        ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
        Random r = new Random(6);
        for (int i = 0; i < 9; i++) {
            engagement(12 + r.nextInt(30), i % 2);
        }
        assertEquals(9, checks.engagements());
        assertTrue(checks.violations(CheckType.HITSELECT_B) > 0, checks.mostEvidence() + " " + raised);
    }

    @Test
    void aThrowDuringTheSilenceEndsIt() {
        for (int i = 0; i < 9; i++) {
            for (int w = 0; w < 9; w++) {
                tick(false);
            }
            ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
            ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
            engagement(9, 0);
        }
        assertEquals(0, checks.engagements());
    }

    /** A hand whose silences all last as long clicks on its own rhythm, whatever hits it. */
    @Test
    void aRhythmIsNoWaiting() {
        for (int i = 0; i < 40; i++) {
            engagement(20, i % 2);
        }
        assertEquals(0, checks.failures(CheckType.HITSELECT_B), checks.mostEvidence() + " " + raised);
    }

    /** The silence counts when the client sees the hit: here the hand was clicking again before the hit arrived. */
    @Test
    void aSilenceThatEndedBeforeTheHitArrivedIsNoWaiting() {
        Random r = new Random(7);
        for (int i = 0; i < 30; i++) {
            for (int w = 12 + r.nextInt(30); w > 0; w--) {
                tick(false);
            }
            ctx.serverTransaction(t++, 0, tx, false);
            ctx.serverEntityVelocity(t++, 1, 0, 3000, 2000);
            ctx.serverTransaction(t++, 0, (short) (tx - 1), false);
            tick(true);
            tick(false);
            ctx.clientTransaction(t++, 0, tx, true);
            ctx.clientTransaction(t++, 0, (short) (tx - 1), true);
            tx -= 2;
            for (int c = 0; c < 30; c++) {
                tick(c % 2 == 0);
            }
        }
        assertEquals(0, checks.engagements());
        assertEquals(0, checks.failures(CheckType.HITSELECT_B), raised.toString());
    }

    @Test
    void humanReactionPasses() {
        for (int i = 0; i < 12; i++) {
            engagement(20, 3 + i % 4);
        }
        assertEquals(12, checks.engagements());
        assertEquals(0, checks.failures(CheckType.HITSELECT_B), raised.toString());
    }

    @Test
    void clickingPlayerIsNotJudged() {
        for (int i = 0; i < 4; i++) {
            engagement(5, 0);
        }
        assertEquals(0, checks.engagements());
    }

    // ---- 1.9+ clients ----------------------------------------------------------------------------------------------

    private static final long TICK = 50_000_000L;

    /** HitSelect on a client of {@code protocol}, ticks 50 ms apart, with the target's box edge at {@code targetX}. */
    private void timed(int protocol, int targetX) {
        ctx.clientVersion(t, protocol);
        ctx.serverEntityTeleport(t++, TARGET, targetX, 64 * 32, 16, true);
        ctx.serverTransaction(t++, 0, (short) -2, false);
        ctx.clientTransaction(t++, 0, (short) -2, true);
        t = 1_000_000_000L;
        for (int i = 0; i < 40; i++) {
            t += TICK;
            tick(false);
        }
        for (int i = 0; i < 60; i++) {
            for (int j = 0; j < 10; j++) {
                t += TICK;
                tick(j == 0);
            }
            for (int j = 0; j < 25; j++) {
                t += TICK;
                tick(j == 0 || j == 3);
            }
        }
    }

    @Test
    void everyReleaseIsJudgedInItsOwnReach() {
        // The box 3.04 from the eye: within reach with 1.8's border of 0.1, out of it from 1.9.
        for (int protocol : new int[]{47, 107, 498, 774}) {
            HitSelectChecksTest near = new HitSelectChecksTest();
            near.timed(protocol, 80);
            assertTrue(near.checks.samples() >= 60, protocol + ": " + near.checks.samples());
            HitSelectChecksTest edge = new HitSelectChecksTest();
            edge.timed(protocol, 123);
            assertEquals(protocol == 47, edge.checks.samples() > 0, protocol + ": " + edge.checks.samples());
        }
    }
}
