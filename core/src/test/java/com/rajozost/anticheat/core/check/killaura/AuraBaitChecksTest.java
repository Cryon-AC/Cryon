package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraK on a player at (0.5, 64, 0.5) with a bait {@link AuraBaitChecks#BAIT_DISTANCE} blocks behind it. */
class AuraBaitChecksTest {

    private static final int BAIT = 1_500_000_000;
    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final CheckConfig config = CheckConfig.defaults().with(CheckType.KILLAURA_K,
            CheckConfig.KILLAURA_K_SETTINGS.withEnabled(true));
    private final AuraBaitChecks checks = new AuraBaitChecks(() -> config, raised::add);
    private long t = 1_000_000_000L;

    AuraBaitChecksTest() {
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        look(0F);
        look(0F);
    }

    /** One tick standing still, looking along yaw (0 = +z, the bait is at -z). */
    private void look(float yaw) {
        t += TICK;
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    private void show() {
        t += TICK;
        checks.baitShown(ctx, t, BAIT, 0.5, 64, 0.5 - AuraBaitChecks.BAIT_DISTANCE);
    }

    private void hit() {
        t += 1_000_000L;
        assertTrue(checks.isBait(BAIT, t));
        checks.baitAttacked(ctx, t);
    }

    @Test
    void behindTheBackThreeTimesIsConfirmed() {
        for (int i = 0; i < 3; i++) {
            show();
            look(0F);
            look(0F);
            hit();
            checks.baitRemoved(t);
        }
        assertEquals(3, checks.failures());
        assertEquals(1, checks.violations());
        assertEquals(3, raised.size());
        assertFalse(raised.get(1).confirmed);
        assertTrue(raised.get(2).confirmed);
        assertEquals(CheckType.KILLAURA_K, raised.get(2).check);
    }

    @Test
    void turningToTheBaitFirstIsNotJudged() {
        show();
        look(0F);
        look(60F);
        look(120F); // 60 degrees off: in view
        look(180F);
        hit();
        assertEquals(0, checks.failures());
        assertEquals(1, checks.hits());
    }

    @Test
    void snapOntoTheBaitAndHitInTheNextTickIsHalfWeight() {
        for (int i = 0; i < 5; i++) {
            look(0F); // the bait goes behind this look
            show();
            look(0F);
            look(180F);
            hit();
            checks.baitRemoved(t);
        }
        assertEquals(5, checks.snapFailures());
        assertEquals(0, checks.behindFailures());
        assertFalse(raised.get(3).confirmed);
        assertTrue(raised.get(4).confirmed);
    }

    @Test
    void snapInTheFirstTickCountsTheLookAtTheSpawn() {
        show(); // the look at the spawn is yaw 0: the bait 180 degrees behind
        look(180F);
        hit();
        assertEquals(1, checks.snapFailures());
        assertEquals(AuraBaitChecks.SNAP_WEIGHT, checks.buffer(), 1e-9);
    }

    @Test
    void snapAfterSeeingItIsNotJudged() {
        show();
        look(180F);
        look(180F); // a tick with the bait in view before the hit
        hit();
        assertEquals(0, checks.failures());
    }

    @Test
    void lookingSidewaysOnTheLastTickIsNotJudged() {
        show();
        look(0F);
        look(80F); // 100 degrees off: past HIDDEN_ANGLE but under LAST_ANGLE
        hit();
        assertEquals(0, checks.failures());
    }

    @Test
    void oneJudgementPerBait() {
        show();
        look(0F);
        hit();
        hit();
        hit();
        assertEquals(1, checks.failures());
        assertEquals(3, checks.hits());
    }

    @Test
    void lateHitsCountOnlyWithinTheWindow() {
        show();
        look(0F);
        checks.baitRemoved(t);
        assertTrue(checks.isBait(BAIT, t + AuraBaitChecks.LATE_NANOS));
        assertFalse(checks.isBait(BAIT, t + AuraBaitChecks.LATE_NANOS + 1));
        assertFalse(checks.isBait(BAIT + 1, t));
    }

    @Test
    void neverShownIsNeverABait() {
        assertFalse(checks.isBait(Integer.MIN_VALUE, Long.MAX_VALUE));
        assertFalse(checks.isBait(BAIT, t));
    }

    /**
     * On a ping under 50 ms most hits of an aura that takes the bait at once come before any flying packet since the
     * spawn. They used to be left out (live test, 2026-12-23: every one of them at 9 ms).
     */
    @Test
    void aHitBeforeAnyTickIsJudgedOnTheLookAtTheSpawn() {
        for (int i = 0; i < 3; i++) {
            show();
            hit();
            checks.baitRemoved(t);
            look(0F);
        }
        assertEquals(3, checks.behindFailures());
        assertTrue(raised.get(2).confirmed);
        // The view had turned 80 degrees since the server chose the place: 100 from the bait is not behind.
        look(80F);
        show();
        hit();
        assertEquals(3, checks.failures());
    }

    @Test
    void aHitBeforeAnyTickWithTheBaitInViewIsNotJudged() {
        look(120F); // 60 degrees off
        show();
        hit();
        assertEquals(0, checks.failures());
    }

    @Test
    void anUnknownLookIsNotJudged() {
        PlayerContext fresh = new PlayerContext(UUID.randomUUID(), "u");
        fresh.serverJoinGame(0, 1);
        checks.baitShown(fresh, t, BAIT, 0.5, 64, 0.5 - AuraBaitChecks.BAIT_DISTANCE);
        checks.baitAttacked(fresh, t + 1);
        assertEquals(0, checks.failures());
    }

    @Test
    void missedBaitsDecay() {
        for (int i = 0; i < 2; i++) {
            show();
            look(0F);
            hit();
            checks.baitRemoved(t);
        }
        assertEquals(2.0D, checks.buffer(), 1e-9);
        for (int i = 0; i < 4; i++) {
            show();
            look(0F);
            checks.baitRemoved(t);
        }
        show(); // the fourth unhit bait is counted here
        assertEquals(2.0D - 4 * CheckConfig.KILLAURA_K_SETTINGS.decay, checks.buffer(), 1e-9);
    }

    @Test
    void disabledNeverReports() {
        AuraBaitChecks off = new AuraBaitChecks(CheckConfig::defaults, raised::add);
        ctx.addTickListener(off);
        for (int i = 0; i < 3; i++) {
            t += TICK;
            off.baitShown(ctx, t, BAIT, 0.5, 64, 0.5 - AuraBaitChecks.BAIT_DISTANCE);
            look(0F);
            off.baitAttacked(ctx, t + 1);
        }
        assertEquals(0, off.failures());
        assertTrue(raised.isEmpty());
    }

    @Test
    void forcedBaitReportsEvenWhenOff() {
        AuraBaitChecks off = new AuraBaitChecks(CheckConfig::defaults, raised::add);
        ctx.addTickListener(off);
        List<String> results = new ArrayList<>();
        t += TICK;
        off.baitShown(ctx, t, BAIT, 0.5, 64, 0.5 - AuraBaitChecks.BAIT_DISTANCE, results::add);
        look(0F);
        look(0F);
        off.baitAttacked(ctx, t + 1);
        off.expireForced(BAIT);              // already hit: nothing more
        t += TICK;
        off.baitShown(ctx, t, BAIT + 1, 0.5, 64, 0.5 - AuraBaitChecks.BAIT_DISTANCE, results::add);
        look(0F);
        off.baitRemoved(t);
        off.expireForced(BAIT + 1);
        assertEquals(2, results.size(), results.toString());
        assertTrue(results.get(0).startsWith("HIT from behind"), results.get(0));
        assertTrue(results.get(1).startsWith("NOT"), results.get(1));
        assertEquals(0, off.failures());
        assertTrue(raised.isEmpty());
    }

    // ---- 1.9+ clients -----------------------------------------------------------------------------------------------

    /** 1.12.2 and 1.18.2 send nothing for a tick without a move or a turn; 1.21.4 ends each with ViaVersion's packet. */
    private static final int[] MODERN = {340, 758, 769};

    private void modern(int protocol) {
        ctx.clientVersion(t, protocol);
        if (protocol >= Protocols.V1_21_2) {
            ctx.clientTickEnd(t);
        }
        for (int i = 0; i < 40; i++) {
            step(0F);
        }
    }

    /** One tick with its flying packet (a client that skips idle ticks sends one when it moved or turned). */
    private void step(float yaw) {
        t += TICK;
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    @Test
    void behindIsConfirmedOnEveryReleaseEvenStandingStill() {
        for (int protocol : MODERN) {
            AuraBaitChecksTest c = new AuraBaitChecksTest();
            c.modern(protocol);
            for (int i = 0; i < 3; i++) {
                c.show();
                if (i == 0) {
                    c.step(0F);
                }
                // Else no packet at all from a client that skips idle ticks, the tick's own from the others.
                for (int j = 0; j < 4; j++) {
                    if (i > 0 && !c.ctx.skipsTicks()) {
                        c.step(0F);
                    } else {
                        c.t += TICK;
                    }
                }
                c.hit();
                c.checks.baitRemoved(c.t);
                c.step(0F);
            }
            assertEquals(3, c.checks.behindFailures(), "" + protocol);
            assertTrue(c.raised.get(2).confirmed);
        }
    }

    @Test
    void snapCountsOnlyWithoutASkippedTickBeforeTheClick() {
        for (int protocol : MODERN) {
            AuraBaitChecksTest c = new AuraBaitChecksTest();
            c.modern(protocol);
            c.show();
            c.step(0F);
            c.step(180F);
            c.hit();
            assertEquals(1, c.checks.snapFailures(), "" + protocol);
            c.checks.baitRemoved(c.t);
            c.t += 48_000_000L;
            c.modern(protocol);
            c.show();
            c.step(0F);
            c.step(180F);
            if (c.ctx.skipsTicks()) {
                // Six ticks looking at it without a packet: time enough for a hand.
                c.t += 6 * TICK;
                c.hit();
                assertEquals(1, c.checks.failures(), "" + protocol);
            }
        }
    }

    /** A sprinting 1.13+ client may be swimming, its eye 0.4 above its feet: judged only where every eye agrees. */
    @Test
    void everyEyeHeightMustAgree() {
        for (int protocol : new int[]{340, 758}) {
            AuraBaitChecksTest c = new AuraBaitChecksTest();
            c.modern(protocol);
            c.ctx.clientEntityAction(c.t, ConnectionEvents.ACTION_START_SPRINTING);
            c.t += TICK;
            // Looking up 60 degrees: 138 degrees from the bait's middle for an eye 1.62 high, 107 for one at 0.4.
            c.ctx.clientFlying(c.t, true, 0.5, 64, 0.5, true, 0F, -60F, true);
            c.show();
            c.t += TICK;
            c.ctx.clientFlying(c.t, true, 0.5, 64, 0.5, true, 0F, -60F, true);
            c.hit();
            assertEquals(protocol == 340 ? 1 : 0, c.checks.failures(), "" + protocol);
        }
    }
}
