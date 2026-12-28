package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class SuspectRulesTest {

    @Test
    void theShippedConfigIsOffAndHoldsTheBuiltInValues() {
        SuspectRules shipped = SuspectRules.read(YamlConfiguration.loadConfiguration(new InputStreamReader(
                SuspectRules.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)));
        SuspectRules builtIn = SuspectRules.DEFAULT;
        assertFalse(shipped.enabled);
        assertFalse(SuspectRules.read(new YamlConfiguration()).enabled);
        assertEquals(builtIn.checks, shipped.checks);
        assertEquals(builtIn.windowNanos, shipped.windowNanos);
        assertEquals(builtIn.damage, shipped.damage);
        assertEquals(builtIn.knockback, shipped.knockback);
        assertEquals(0.8D, shipped.damage, 1e-9);
        assertEquals(1.15D, shipped.knockback, 1e-9);
    }

    /** No setting turns a suspect into a player who cannot fight, or makes one out of nobody's flags. */
    @Test
    void valuesStayInRange() {
        SuspectRules wild = new SuspectRules(true, 0, -5L, 500, 5000);
        assertTrue(wild.checks == 1 && wild.windowNanos > 0L);
        assertEquals(0.1D, wild.damage, 1e-9);
        assertEquals(2.0D, wild.knockback, 1e-9);
        SuspectRules none = new SuspectRules(true, 2, 180L, -20, -20);
        assertTrue(none.damage == 1.0D && none.knockback == 1.0D);
    }
}
