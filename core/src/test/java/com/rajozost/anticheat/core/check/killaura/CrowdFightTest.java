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

/** KillAuraM with several moving opponents: hands and switch auras of {@link AuraSimulation}. */
class CrowdFightTest {

    private final List<Violation> raised = new ArrayList<>();
    private KillAuraChecks checks;

    private void fight(AuraSimulation.Profile p, long seed) {
        raised.clear();
        PlayerContext player = new PlayerContext(new UUID(1L, seed), "t");
        checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        player.addListeners(checks);
        new AuraSimulation(p, seed).run(player);
    }

    private static AuraSimulation.Profile crowd(int opponents, double arc, double minutes) {
        AuraSimulation.Profile p = new AuraSimulation.Profile();
        p.opponents = opponents;
        p.arc = arc;
        p.durationMs = minutes * 60_000.0D;
        return p;
    }

    /**
     * Fights with pauses, and fights of half a minute and more without one. Until 2026-12-22 three players within half a
     * second were enough for KillAuraM: it confirmed the hands in 71 of the 72 fights with pauses.
     */
    @Test
    void handsPassKillAuraM() {
        double most = 0.0D;
        for (int opponents : new int[]{3, 4, 6}) {
            for (double arc : new double[]{0.0D, 60.0D, 120.0D, 180.0D}) {
                for (int switches : new int[]{0, 1, 2}) {
                    for (long seed = 1; seed <= 3; seed++) {
                        AuraSimulation.Profile p = crowd(opponents, arc, 3.0D);
                        p.handSwitches = switches;
                        p.fps = seed == 1 ? 140.0D : 60.0D;
                        p.cps = seed == 1 ? 9.0D : 13.0D;
                        p.fightMs = seed == 3 ? 30_000.0D : p.fightMs;
                        fight(p, seed);
                        String fight = opponents + " opponents within " + arc + " degrees, switches " + switches;
                        assertTrue(checks.judged(CheckType.KILLAURA_M) > 50, fight);
                        assertEquals(0, checks.failures(CheckType.KILLAURA_M), fight);
                        most = Math.max(most, checks.mostOwed());
                    }
                }
            }
        }
        System.out.printf("KillAuraM, hands in a crowd: at most %.1f of %.0f ticks owed%n", most,
                MultiTargetCheck.OWED_LIMIT);
        assertTrue(most < 0.5D * MultiTargetCheck.OWED_LIMIT, "owed " + most + " ticks");
    }

    /** An aura that takes the next of three players every {@code ticks} ticks, up to a hit every 200 ms. */
    @Test
    void switchAurasFailKillAuraM() {
        for (int ticks = 1; ticks <= 4; ticks++) {
            for (double arc : new double[]{0.0D, 180.0D}) {
                AuraSimulation.Profile p = crowd(3, arc, 2.0D);
                p.aura = true;
                p.switchTicks = ticks;
                fight(p, 1L);
                assertTrue(checks.violations(CheckType.KILLAURA_M) >= 2,
                        "next player every " + ticks + " ticks within " + arc + " degrees");
            }
        }
    }
}
