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

/** KillAuraM: three players stand around the attacker, 2 blocks away. */
class MultiTargetTest {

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
        ctx.serverSpawnPlayer(2, 7, 80, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, 8, -48, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, 9, 16, 64 * 32, 80);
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

    private void fight(int[] targets, int gap) {
        for (int round = 0; round < 6; round++) {
            for (int target : targets) {
                hit(target);
                for (int i = 1; i < gap; i++) {
                    tick();
                }
            }
            for (int i = 0; i < 30; i++) {
                tick();
            }
        }
    }

    @Test
    void switchAuraOverThreeTargetsFails() {
        fight(new int[]{7, 8, 9}, 3);
        assertTrue(checks.failures(CheckType.KILLAURA_M) >= 1, raised.toString());
        assertTrue(checks.violations(CheckType.KILLAURA_M) >= 1, raised.toString());
    }

    @Test
    void slowSwitchPasses() {
        // Three targets, but 6 ticks between the hits: the third comes 12 ticks after the first.
        fight(new int[]{7, 8, 9}, 6);
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
    }

    @Test
    void twoTargetsPass() {
        fight(new int[]{7, 8, 7, 8}, 2);
        assertEquals(0, checks.failures(CheckType.KILLAURA_M), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_M) > 0);
    }
}
