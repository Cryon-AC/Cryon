package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Hits of a vanilla client and of a Reach cheat on slimes that move and teleport, over a line with jitter. */
class SlimeCombatSimulationTest {

    private int judged;
    private int refused;

    private void fight(int size, double reach, double minHit) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 3;
        cfg.ticks = 2400;
        cfg.mobType = 55;
        cfg.slimeSize = size;
        cfg.reach = reach;
        cfg.minHitDistance = minHit;
        CheckConfig checks = CheckConfig.defaults();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        judged = 0;
        refused = 0;
        ctx.addAttackListener(new AttackListener() {
            @Override
            public void onAttack(PlayerContext player, AttackResult a) {
                assertEquals(AttackResult.Status.OK, a.status);
                judged++;
                refused += HitValidator.verdict(checks, a) == HitValidator.ALLOW ? 0 : 1;
            }

            @Override
            public boolean acceptsMobs() {
                return true;
            }
        });
        new VanillaCombatSimulation(cfg).run(ctx);
    }

    @Test
    void vanillaHitsAreAllowed() {
        for (int size : new int[]{1, 2, 4}) {
            fight(size, 3.0, 0.0);
            assertTrue(judged > 300, "size " + size + ": " + judged);
            assertEquals(0, refused, "size " + size);
        }
    }

    @Test
    void reachIsRefused() {
        fight(2, 3.4, 3.05);
        assertTrue(judged > 100 && refused >= judged * 0.95, refused + " of " + judged);
    }
}
