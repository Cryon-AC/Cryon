package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Legit duels on the knockback servers really send ({@code docs/checks/velocity.md}, "Knockback profiles"): sprint hits
 * from the front (0.46 up on the ground), a kit/HCF knockback plugin's values, burning (fire's {@code S12} with the
 * server's own motion every second) and a Punch II bow shot at itself. The red team's attacks at their vanilla setting,
 * every seed, without the floor: no movement, velocity or knockback-delay check may flag.
 */
class KnockbackProfilesTest {

    @Test
    void legitFightsOnRealKnockbackNeverFlag() throws IOException {
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        RedTeam team = new RedTeam(cfg, 1);
        int run = 0;
        for (RedTeam.Attack a : RedTeam.all()) {
            if (!a.id.equals("velocity-hcf") && !a.id.equals("velocity-phantomjump")) {
                continue;
            }
            run++;
            a.floor = false;
            RedTeam.Eval e = team.evaluate(a, a.vanilla.clone(), a.seeds, true);
            assertTrue(e.flags.isEmpty(), a.id + " (legit): " + RedTeam.flags(e.flags));
        }
        assertEquals(2, run);
    }
}
