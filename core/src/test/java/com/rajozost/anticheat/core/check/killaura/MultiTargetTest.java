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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraM: three players stand around the attacker, 2 blocks away, or side by side ({@link CrowdFightTest}: moving). */
class MultiTargetTest {

    /** Three players around the attacker, 90 degrees apart. */
    private static final int EAST = 7;
    private static final int WEST = 8;
    private static final int SOUTH = 9;
    /** On both sides of {@link #SOUTH}, 0.7 blocks away: 8 degrees lie between the two. */
    private static final int SOUTH_EAST = 10;
    private static final int SOUTH_WEST = 11;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    MultiTargetTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, EAST, 80, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, WEST, -48, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, SOUTH, 16, 64 * 32, 80);
        ctx.serverSpawnPlayer(2, SOUTH_EAST, 38, 64 * 32, 80);
        ctx.serverSpawnPlayer(2, SOUTH_WEST, -6, 64 * 32, 80);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
    }

    private void hit(int target) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, target);
        tick();
    }

    /** 20 rounds over the targets, a hit every {@code gap} ticks. */
    private void fight(int[] targets, int gap) {
        for (int round = 0; round < 20; round++) {
            for (int target : targets) {
                hit(target);
                for (int i = 1; i < gap; i++) {
                    tick();
                }
            }
        }
    }

    @Test
    void switchAuraOverThreeTargetsFails() {
        fight(new int[]{EAST, WEST, SOUTH}, 3);
        assertTrue(checks.failures(CheckType.KILLAURA_M) >= 3, raised.toString());
        assertTrue(checks.violations(CheckType.KILLAURA_M) >= 2, raised.toString());
    }

    @Test
    void slowSwitchPasses() {
        // Three targets, but 6 ticks between the hits: the third comes 12 ticks after the first.
        fight(new int[]{EAST, WEST, SOUTH}, 6);
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
    }

    @Test
    void twoTargetsPass() {
        fight(new int[]{EAST, WEST, EAST, WEST}, 2);
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_M) > 0);
    }

    /** Three players side by side: the crosshair hardly moves from one to the next, however fast the clicks. */
    @Test
    void threePlayersSideBySidePass() {
        fight(new int[]{SOUTH_WEST, SOUTH, SOUTH_EAST, SOUTH}, 1);
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_M) > 0);
    }

    /** One flick over three players takes a hand no longer than its way: only turning back takes a stop. */
    @Test
    void oneSweepOverThreePlayersPasses() {
        for (int round = 0; round < 10; round++) {
            hit(WEST);
            hit(SOUTH);
            tick();
            hit(EAST);
            for (int i = 0; i < 12; i++) {
                tick();
            }
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
    }
}
