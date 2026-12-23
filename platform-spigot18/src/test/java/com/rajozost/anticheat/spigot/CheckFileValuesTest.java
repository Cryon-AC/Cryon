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
        // The long config still lists BacktrackD and CombatScoreA (removed): their removal is logged too.
        assertTrue(log.contains("config.yml: checks.BacktrackD removed, that check no longer exists (STATUS.md)"),
                log.toString());
        assertTrue(log.contains("config.yml: checks.CombatScoreA removed, that check no longer exists (STATUS.md)"),
                log.toString());
        assertFalse(file.isSet("checks.CombatScoreA"));
        assertTrue(log.stream().anyMatch(l -> l.startsWith("config.yml: checks.ReachB.threshold was the old default 2.5")),
                log.toString());
    }

    /** A retired default is removed once; an owner who sets the old value again afterwards keeps it. */
    @Test
    void retiredDefaultRunsOnce() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set(CheckFileValues.SHORT_CONFIG_MIGRATION, true);
        file.set("checks.KnockbackDisplaceC.enabled", false);
        assertTrue(CheckFileValues.migrate(file, retired(), s -> { }));
        assertFalse(file.isSet("checks.KnockbackDisplaceC.enabled"));
        assertEquals(retired().length, file.getInt(CheckFileValues.RETIRED_MIGRATION));
        file.set("checks.KnockbackDisplaceC.enabled", false);
        assertFalse(CheckFileValues.migrate(file, retired(), s -> { }));
        assertFalse(file.getBoolean("checks.KnockbackDisplaceC.enabled", true));
    }

    /** A retired check's values are removed, owner changes too: the check no longer runs. */
    @Test
    void removedCheckValuesGo() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set(CheckFileValues.SHORT_CONFIG_MIGRATION, true);
        file.set(CheckFileValues.RETIRED_MIGRATION, retired().length);
        file.set("checks.BacktrackD.enabled", false);
        file.set("checks.BacktrackD.ban-weight", 15.0D);
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, retired(), log::add));
        assertFalse(file.isSet("checks.BacktrackD"));
        assertTrue(log.get(0).startsWith("config.yml: checks.BacktrackD removed"), log.get(0));
        assertFalse(CheckFileValues.migrate(file, retired(), log::add));
    }

    /** An owner's config.yml with every removed check in it, some with values of their own: all go, nothing breaks. */
    @Test
    void everyRemovedCheckLeavesAnOldConfig() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        for (String id : CheckFileValues.REMOVED_CHECKS) {
            assertNull(CheckType.byId(id), id);
            file.set("checks." + id + ".enabled", true);
            file.set("checks." + id + ".margin", 0.5D);
        }
        file.set("checks.ReachA.enabled", false);
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, retired(), log::add));
        assertEquals(java.util.Collections.singleton("ReachA"), file.getConfigurationSection("checks").getKeys(false));
        for (String id : CheckFileValues.REMOVED_CHECKS) {
            assertTrue(log.contains("config.yml: checks." + id + " removed, that check no longer exists (STATUS.md)"), id);
        }
    }

    /** The shipped config.yml has every migration applied, so a fresh install never rewrites (and strips) it. */
    @Test
    void shippedConfigNeedsNoMigration() throws Exception {
        YamlConfiguration file = read("/config.yml");
        assertFalse(CheckFileValues.migrate(file, retired(), s -> { }));
        for (String key : new String[]{CheckService.DISPLACE_OFF_MIGRATION, CheckService.PREDICTION_SETBACK_MIGRATION,
                CheckService.CLONE_CAP_MIGRATION, CheckService.CANCEL_HITS_MIGRATION,
                CheckService.VERSION_KICK_MIGRATION}) {
            assertTrue(file.getBoolean(key), key);
        }
    }

    @Test
    void writingTheDefaultRemovesTheKeyAndEmptySection() {
        YamlConfiguration file = new YamlConfiguration();
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", false);
        assertFalse(file.getBoolean("checks.ReachA.alerts", true));
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", true);
        assertNull(file.get("checks.ReachA"));
        // 0 and 0.0 are the same default.
        CheckFileValues.set(file, CheckType.BLINK_D, "ban-weight", 0);
        assertNull(file.get("checks.BlinkD"));
    }

    @Test
    void everyRegisteredDefaultCanBeOmittedAndEachOverrideRoundTrips() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set("alerts.cooldown-ms", 123);
        for (CheckType type : CheckType.values()) {
            for (String key : CheckFileValues.KEYS) {
                Object value = CheckFileValues.defaultValue(type, key);
                CheckFileValues.set(file, type, key, value);
                assertFalse(file.isSet("checks." + type.id() + "." + key));
                Object changed = value instanceof Boolean ? !((Boolean) value)
                        : ((Number) value).doubleValue() + 1.0D;
                CheckFileValues.set(file, type, key, changed);
                assertTrue(CheckFileValues.same(file.get("checks." + type.id() + "." + key), changed));
            }
        }
        YamlConfiguration reloaded = new YamlConfiguration();
        reloaded.loadFromString(file.saveToString());
        for (CheckType type : CheckType.values()) {
            for (String key : CheckFileValues.KEYS) {
                String path = "checks." + type.id() + "." + key;
                assertTrue(CheckFileValues.same(file.get(path), reloaded.get(path)), path);
                CheckFileValues.set(reloaded, type, key, CheckFileValues.defaultValue(type, key));
            }
            assertNull(reloaded.get("checks." + type.id()));
        }
        assertTrue(left(reloaded).isEmpty());
        assertEquals(123, reloaded.getInt("alerts.cooldown-ms"));
    }

    @Test
    void clearingOneOverrideDoesNotRemoveAnother() {
        YamlConfiguration file = new YamlConfiguration();
        CheckType type = CheckType.REACH_A;
        CheckFileValues.set(file, type, "alerts", false);
        CheckFileValues.set(file, type, "enabled", false);
        CheckFileValues.set(file, type, "alerts", CheckFileValues.defaultValue(type, "alerts"));
        assertFalse(file.isSet("checks.ReachA.alerts"));
        assertTrue(file.isSet("checks.ReachA.enabled"));
        assertFalse(file.getBoolean("checks.ReachA.enabled", true));
    }


    @Test
    void unknownKeysAndDifferentYamlTypesAreNotTreatedAsDefaults() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> CheckFileValues.defaultValue(CheckType.REACH_A, "invalid"));
        assertFalse(CheckFileValues.same(null, 0));
        assertFalse(CheckFileValues.same("0", 0));
        assertFalse(CheckFileValues.same(false, 0));
        assertTrue(CheckFileValues.same(2, 2.0D));
    }

}
