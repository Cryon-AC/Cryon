package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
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

    @Test
    void noTickSinceTheSpawnIsNotJudged() {
        show();
        hit();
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
}
