package com.rajozost.anticheat.core.check.hitselect;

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
        ctx.addFlagListener(checks);
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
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
        cheat(r, cps, ticks, fake, 10);
    }

    /** {@code wait}: the first tick after a landed hit whose click the module lets through. */
    private void cheat(Random r, double cps, int ticks, int fake, int wait) {
        int nextClick = 0;
        int sinceLanded = 100;
        for (int i = 0; i < ticks; i++) {
            sinceLanded++;
            boolean click = false;
            if (--nextClick <= 0) {
                nextClick = interval(r, cps);
                click = sinceLanded >= wait;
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

    @Test
    void hitSelectOnTheServersHurtTimeFails() {
        // "Use server attack time": the module waits for the server's hurt animation, so the pause is 10 ticks plus the
        // round trip (4 ticks at 200 ms). The first click comes in tick 14-15: HitSelectA's 10-12 never hold it.
        cheat(new Random(5), 12.0D, 1600, FAKE_NONE, 14);
        assertEquals(0, checks.failures(CheckType.HITSELECT_A), raised.toString());
        assertTrue(checks.bestLateBand() >= 19, "best " + checks.bestLateBand());
        assertTrue(checks.failures(CheckType.HITSELECT_C) >= 3, raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.HITSELECT_C), raised.toString());
    }

    @Test
    void patientHandThatIsNeverEarlyPasses() {
        // A hand that never clicks into the pause but re-engages whenever its aim is back on the target: tick 13-24.
        Random r = new Random(6);
        int wait = 0;
        int sinceLanded = 100;
        for (int i = 0; i < 4000; i++) {
            sinceLanded++;
            boolean click = sinceLanded >= wait;
            if (click) {
                sinceLanded = 0;
                wait = 13 + r.nextInt(12);
            }
            tick(click);
        }
        assertTrue(checks.samples() > 100, "samples " + checks.samples());
        assertTrue(checks.bestLateBand() < 17, "best " + checks.bestLateBand());
        assertEquals(0, checks.failures(CheckType.HITSELECT_C), raised.toString());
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
        for (int i = 0; i < 5; i++) {
            engagement(20, i % 2);
        }
        assertEquals(5, checks.engagements());
        assertTrue(checks.violations(CheckType.HITSELECT_B) > 0, raised.toString());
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
}
