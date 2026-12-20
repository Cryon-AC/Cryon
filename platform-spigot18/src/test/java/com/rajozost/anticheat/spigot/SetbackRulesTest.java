package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class SetbackRulesTest {

    @Test
    void shippedConfigGivesTheDefaults() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        try (Reader in = new InputStreamReader(SetbackRulesTest.class.getResourceAsStream("/config.yml"),
                StandardCharsets.UTF_8)) {
            file.load(in);
        }
        SetbackRules r = SetbackRules.read(file);
        assertEquals(SetbackRules.DEFAULT_MAX_UNANSWERED, r.maxUnanswered);
        assertEquals(SetbackRules.DEFAULT.windowNanos, r.windowNanos);
        assertTrue(r.resyncBlocks);
    }

    @Test
    void valuesAreClamped() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("mitigation.setback-loop.max-unanswered", 500);
        file.set("mitigation.setback-loop.window-seconds", -3);
        file.set("mitigation.setback-resync-blocks", false);
        SetbackRules r = SetbackRules.read(file);
        assertEquals(32, r.maxUnanswered);
        assertEquals(0L, r.windowNanos);
        assertFalse(r.resyncBlocks);
        file.set("mitigation.setback-loop.max-unanswered", 0);
        assertEquals(1, SetbackRules.read(file).maxUnanswered);
    }

    @Test
    void setbackVlDefaultsToTheFirstConfirmedViolation() {
        Punishments p = Punishments.defaults();
        assertEquals(1, p.setbackVl(CheckType.SPEED_A));
        assertEquals(1, CheckFileValues.defaultValue(CheckType.SPEED_A, "setback-vl"));
        Punishments q = p.withSetbackVl(CheckType.SPEED_A, 3).withMitigate(CheckType.SPEED_A, false);
        assertEquals(3, q.setbackVl(CheckType.SPEED_A));
        assertFalse(q.mitigate(CheckType.SPEED_A));
        assertEquals(1, q.withSetbackVl(CheckType.FLY_A, -2).setbackVl(CheckType.FLY_A));
        assertEquals(1, p.setbackVl(CheckType.SPEED_A));
    }
}
