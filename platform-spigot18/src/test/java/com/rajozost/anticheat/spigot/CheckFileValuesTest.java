package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class CheckFileValuesTest {

    private static YamlConfiguration read(String resource) throws Exception {
        try (Reader in = new InputStreamReader(CheckFileValuesTest.class.getResourceAsStream(resource),
                StandardCharsets.UTF_8)) {
            YamlConfiguration file = new YamlConfiguration();
            file.load(in);
            return file;
        }
    }

    private static Object[][] retired() throws Exception {
        Field f = CheckService.class.getDeclaredField("RETIRED_DEFAULTS");
        f.setAccessible(true);
        return (Object[][]) f.get(null);
    }

    private static List<String> left(ConfigurationSection file) {
        List<String> keys = new ArrayList<>();
        ConfigurationSection checks = file.getConfigurationSection("checks");
        if (checks != null) {
            for (String key : checks.getKeys(true)) {
                if (!checks.isConfigurationSection(key)) {
                    keys.add(key + " = " + checks.get(key));
                }
            }
        }
        return keys;
    }

    /** The last config.yml that listed every check: an untouched one keeps no check value, so nothing changes. */
    @Test
    void untouchedLongConfigKeepsNoCheckValue() throws Exception {
        YamlConfiguration file = read("/migration/config-long-2026-12-16.yml");
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, retired(), log::add));
        assertEquals(new ArrayList<String>(), left(file));
        assertTrue(file.getBoolean(CheckFileValues.SHORT_CONFIG_MIGRATION));
        // General settings stay.
        assertEquals(2000, file.getInt("mitigation.cancel-hits-ms"));
        assertFalse(CheckFileValues.migrate(file, retired(), log::add));
    }

    @Test
    void ownerChangesStayAndRetiredDefaultsGo() throws Exception {
        YamlConfiguration file = read("/migration/config-long-2026-12-16.yml");
        file.set("checks.ReachA.alerts", false);
        file.set("checks.TimerA.ban-vl", 7);
        file.set("checks.ReachB.threshold", 2.5D);
        List<String> log = new ArrayList<>();
        CheckFileValues.migrate(file, retired(), log::add);
        List<String> expected = new ArrayList<>();
        expected.add("ReachA.alerts = false");
        expected.add("TimerA.ban-vl = 7");
        assertEquals(expected, left(file));
        assertTrue(log.get(0).startsWith("config.yml: checks.ReachB.threshold was the old default 2.5"), log.get(0));
    }

    @Test
    void writingTheDefaultRemovesTheKeyAndEmptySection() {
        YamlConfiguration file = new YamlConfiguration();
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", false);
        assertFalse(file.getBoolean("checks.ReachA.alerts", true));
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", true);
        assertNull(file.get("checks.ReachA"));
        // 0 and 0.0 are the same default.
        CheckFileValues.set(file, CheckType.BLINK_A, "ban-weight", 0);
        assertNull(file.get("checks.BlinkA"));
    }
}
