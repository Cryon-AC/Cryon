package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ReachC: right clicks on entities beyond the 1.8.9 entity reach. */
class ReachCTest {

    private static final float EYE = 1.62F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, raised::add);
    private short nextTx = -1;
    private long t = 10;

    ReachCTest() {
        ctx.addInteractListener(checks);
        ctx.serverJoinGame(0, 1);
    }

    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t++, 0, id, true);
    }

    /** Target 7 with its feet at x = {@code blocks} (a mob of {@code mobType}, or a player for -1); attacker at x = 0. */
    private void setUp(int mobType, double blocks) {
        int fx = (int) Math.round(blocks * 32);
        if (mobType < 0) {
            ctx.serverSpawnPlayer(t++, 7, fx, 64 * 32, 0);
        } else {
            ctx.serverSpawnMob(t++, 7, mobType, fx, 64 * 32, 0);
        }
        sync();
        ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
        sync();
        ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
    }

    /** A vanilla right click along +x at eye height: INTERACT_AT on the near face, then INTERACT. */
    private void rightClick(float halfWidth) {
        ctx.clientInteractEntity(t, 7, true, -(halfWidth + 0.1F), EYE, 0F);
        ctx.clientInteractEntity(t++, 7, false, 0F, 0F, 0F);
        ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
    }

    @Test
    void rightClickWithinReachPasses() {
        setUp(-1, 3.3); // sent as 3.3125: hit point 2.9125 away
        for (int i = 0; i < 10; i++) {
            rightClick(0.3F);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(10, checks.judgedRightClicks(), "the INTERACT of each click is not judged again");
    }

    @Test
    void autoBlockRangeFailsAndConfirms() {
        setUp(-1, 4.5);
        rightClick(0.3F);
        rightClick(0.3F);
        assertEquals(2, checks.failedAttacks(CheckType.REACH_C));
        assertEquals(1, checks.violations(CheckType.REACH_C));
        assertEquals(4.5 - 0.4 - 3.0, raised.get(0).magnitude, 1e-4);
        assertTrue(raised.get(0).detail.contains("hit point"), raised.get(0).detail);
    }

    @Test
    void hitPointJustBeyondReachFails() {
        setUp(-1, 3.4375); // 110/32: near face 3.0375 away
        rightClick(0.3F);
        assertEquals(1, checks.failedAttacks(CheckType.REACH_C));
    }

    @Test
    void interactAloneIsJudgedOnTheBox() {
        setUp(-1, 4.5);
        ctx.clientInteractEntity(t++, 7, false, 0F, 0F, 0F);
        assertEquals(1, checks.failedAttacks(CheckType.REACH_C));
        assertTrue(raised.get(0).detail.contains("without hit point"), raised.get(0).detail);
    }

    @Test
    void creativeReachIsSix() {
        ctx.serverGameMode(t++, 1);
        sync();
        setUp(-1, 5.5);
        rightClick(0.3F);
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void mobsAreJudgedWithTheirBox() {
        setUp(52, 3.6); // spider, half width 0.7: near face 2.8 away
        rightClick(0.7F);
        assertTrue(raised.isEmpty(), raised.toString());
        setUp(54, 4.5); // zombie
        rightClick(0.3F);
        assertEquals(1, checks.failedAttacks(CheckType.REACH_C));
        assertTrue(raised.get(0).detail.contains("Zombie"), raised.get(0).detail);
    }

    @Test
    void unknownTargetIsNotJudged() {
        setUp(-1, 4.5);
        ctx.clientInteractEntity(t, 99, true, -0.4F, EYE, 0F);
        ctx.clientInteractEntity(t++, 99, false, 0F, 0F, 0F);
        assertEquals(0, checks.judgedRightClicks());
    }
}
