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

/** Hits of a vanilla client and of a Reach cheat on slimes and babies that move and teleport, over a line with jitter. */
class SizedMobCombatSimulationTest {

    /** 1.7.10, 1.8 and each box they have had since: 1.12.2, 1.14.4, 1.20.4, 1.21.11, 26.1, 26.4. */
    private static final int[] PROTOCOLS = {5, 47, 340, 498, 765, 774, 775, 778};

    /** Zombie, cow, villager. */
    private static final int[] BABIES = {54, 92, 120};

    private int judged;
    private int refused;

    /** {@code size}: of a slime; 0 for a baby of another {@code type}. */
    private void fight(int protocol, int type, int size, double reach, double minHit) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 3;
        cfg.protocol = protocol;
        cfg.tickEnd = protocol >= 768;
        cfg.ticks = 2400;
        cfg.mobType = type;
        cfg.slimeSize = size;
        cfg.baby = size == 0;
        cfg.reach = reach;
        cfg.minHitDistance = minHit;
        CheckConfig checks = CheckConfig.defaults();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        judged = 0;
        refused = 0;
        ctx.addAttackListener(new AttackListener() {
            @Override
            public void onAttack(PlayerContext player, AttackResult a) {
                if (a.status == AttackResult.Status.NO_ATTACKER_STATE && judged == 0) {
                    return; // a hit before the client's first position
                }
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
        for (int protocol : PROTOCOLS) {
            for (int size : new int[]{1, 2, 4}) {
                fight(protocol, 55, size, 3.0, 0.0);
                assertTrue(judged > 100, protocol + ", size " + size + ": " + judged);
                assertEquals(0, refused, protocol + ", size " + size);
            }
        }
    }

    @Test
    void vanillaHitsOnBabiesAreAllowed() {
        for (int protocol : PROTOCOLS) {
            for (int type : BABIES) {
                fight(protocol, type, 0, 3.0, 0.0);
                assertTrue(judged > 50, protocol + ", type " + type + ": " + judged);
                assertEquals(0, refused, protocol + ", type " + type);
            }
        }
    }

    @Test
    void reachIsRefused() {
        for (int protocol : PROTOCOLS) {
            reachIsRefused(protocol, 55, 2);
            // Not a calf: this cheat looks above it and hits only its top edge, where a bit of lag is worth much reach.
            reachIsRefused(protocol, 54, 0);
            reachIsRefused(protocol, 120, 0);
        }
    }

    private void reachIsRefused(int protocol, int type, int size) {
        fight(protocol, type, size, 3.4, 3.05);
        // From 1.21.11 the item in hand may widen the pick; a zombie's hits are refused as rarely there (70 %).
        double least = protocol >= 774 ? 0.5 : 0.9;
        assertTrue(judged > 50 && refused >= judged * least,
                protocol + ", type " + type + ": " + refused + " of " + judged);
    }
}
