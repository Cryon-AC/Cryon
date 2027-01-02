package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import java.io.InputStreamReader;
import java.io.Reader;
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
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
        assertEquals(new ArrayList<String>(), left(file));
        assertTrue(file.getBoolean(CheckFileValues.SHORT_CONFIG_MIGRATION));
        // General settings stay.
        assertEquals(2000, file.getInt("mitigation.cancel-hits-ms"));
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
    }

    @Test
    void ownerChangesStayAndRetiredDefaultsGo() throws Exception {
        YamlConfiguration file = read("/migration/config-long-2026-12-16.yml");
        file.set("checks.ReachA.alerts", false);
        file.set("checks.TimerA.ban-vl", 7);
        file.set("checks.ReachB.threshold", 2.5D);
        List<String> log = new ArrayList<>();
        CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add);
        List<String> expected = new ArrayList<>();
        expected.add("Reach.rules.A.alerts = false");
        // B and MisplaceB became signs of A, and go on alerting as they did in this file.
        expected.add("Reach.rules.B.alerts = true");
        expected.add("Reach.rules.MisplaceB.alerts = true");
        expected.add("Timer.rules.A.ban-vl = 7");
        assertEquals(expected, left(file));
        // The long config still lists BacktrackD and CombatScoreA (removed): their removal is logged too.
        assertTrue(log.contains("config.yml: checks.BacktrackD removed, that check no longer exists (STATUS.md)"),
                log.toString());
        assertTrue(log.contains("config.yml: checks.CombatScoreA removed, that check no longer exists (STATUS.md)"),
                log.toString());
        assertFalse(file.isSet("checks.CombatScoreA"));
        assertTrue(log.stream().anyMatch(l -> l.startsWith("config.yml: checks.Reach.rules.B.threshold was the old default 2.5")),
                log.toString());
    }

    /** A retired default is removed once; an owner who sets the old value again afterwards keeps it. */
    @Test
    void retiredDefaultRunsOnce() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set(CheckFileValues.SHORT_CONFIG_MIGRATION, true);
        file.set("checks.KnockbackDisplaceC.enabled", false);
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        assertFalse(file.isSet("checks.KillAura.rules.KnockbackDisplaceC.enabled"));
        assertEquals(ConfigMigrations.RETIRED_DEFAULTS.length, file.getInt(CheckFileValues.RETIRED_MIGRATION));
        file.set("checks.KillAura.rules.KnockbackDisplaceC.enabled", false);
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        assertFalse(file.getBoolean("checks.KillAura.rules.KnockbackDisplaceC.enabled", true));
    }

    /** A retired check's values are removed, owner changes too: the check no longer runs. */
    @Test
    void removedCheckValuesGo() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set(CheckFileValues.SHORT_CONFIG_MIGRATION, true);
        file.set(CheckFileValues.RETIRED_MIGRATION, ConfigMigrations.RETIRED_DEFAULTS.length);
        file.set("checks.BacktrackD.enabled", false);
        file.set("checks.BacktrackD.ban-weight", 15.0D);
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
        assertFalse(file.isSet("checks.BacktrackD"));
        assertTrue(log.get(0).startsWith("config.yml: checks.BacktrackD removed"), log.get(0));
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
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
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
        assertEquals(java.util.Arrays.asList("Reach.rules.A.enabled = false", "Reach.rules.B.enabled = true",
                "Reach.rules.MisplaceB.enabled = true"), left(file));
        for (String id : CheckFileValues.REMOVED_CHECKS) {
            assertTrue(log.contains("config.yml: checks." + id + " removed, that check no longer exists (STATUS.md)"), id);
        }
    }

    /** The settings of removed features go, a webhook address with them; their neighbours stay. */
    @Test
    void removedSettingsLeaveAnOldConfig() throws Exception {
        YamlConfiguration file = read("/migration/config-long-2026-12-16.yml");
        CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, l -> { });
        file.set("discord.webhook-url", "x");
        file.set("alts.discord", true);
        file.set("alts.enabled", false);
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
        for (String path : CheckFileValues.REMOVED_SETTINGS) {
            assertFalse(file.isSet(path), path);
        }
        assertFalse(file.getBoolean("alts.enabled", true));
        assertEquals(2, log.size(), log.toString());
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
    }

    /** The shipped config.yml has every migration applied, so a fresh install never rewrites (and strips) it. */
    @Test
    void shippedConfigNeedsNoMigration() throws Exception {
        YamlConfiguration file = read("/config.yml");
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        for (String key : new String[]{ConfigMigrations.PREDICTION_SETBACK_MIGRATION,
                ConfigMigrations.CANCEL_HITS_MIGRATION, ConfigMigrations.VERSION_LET_IN_MIGRATION}) {
            assertTrue(file.getBoolean(key), key);
        }
    }

    @Test
    void writingTheDefaultRemovesTheKeyAndEmptySection() {
        YamlConfiguration file = new YamlConfiguration();
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", false);
        assertFalse(file.getBoolean("checks.Reach.rules.A.alerts", true));
        CheckFileValues.set(file, CheckType.REACH_A, "alerts", true);
        assertNull(file.get("checks.Reach"));
        // 0 and 0.0 are the same default.
        CheckFileValues.set(file, CheckType.BLINK_D, "ban-weight", 0);
        assertNull(file.get("checks.Blink"));
    }

    @Test
    void everyRegisteredDefaultCanBeOmittedAndEachOverrideRoundTrips() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set("alerts.cooldown-ms", 123);
        // Signs first, while their rule has nothing for them to follow.
        List<CheckType> types = new ArrayList<>(RuleGroups.leadsFirst());
        java.util.Collections.reverse(types);
        for (CheckType type : types) {
            for (String key : CheckFileValues.KEYS) {
                Object value = CheckFileValues.defaultValue(type, key);
                CheckFileValues.set(file, type, key, value);
                assertFalse(file.isSet(CheckFileValues.path(type, key)));
                Object changed = value instanceof Boolean ? !((Boolean) value)
                        : ((Number) value).doubleValue() + 1.0D;
                CheckFileValues.set(file, type, key, changed);
                assertTrue(CheckFileValues.same(file.get(CheckFileValues.path(type, key)), changed));
            }
        }
        YamlConfiguration reloaded = new YamlConfiguration();
        reloaded.loadFromString(file.saveToString());
        for (CheckType type : RuleGroups.leadsFirst()) {
            for (String key : CheckFileValues.KEYS) {
                String path = CheckFileValues.path(type, key);
                assertTrue(CheckFileValues.same(file.get(path), reloaded.get(path)), path);
                CheckFileValues.set(reloaded, type, key, CheckFileValues.defaultValue(type, key));
            }
            assertNull(reloaded.get("checks." + Check.of(type).label() + ".rules." + Check.key(type)));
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
        assertFalse(file.isSet("checks.Reach.rules.A.alerts"));
        assertTrue(file.isSet("checks.Reach.rules.A.enabled"));
        assertFalse(file.getBoolean("checks.Reach.rules.A.enabled", true));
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

    /** What a rule ran with before the checks were gathered: its own section or the default. */
    private static Object before(ConfigurationSection file, CheckType type, String key) {
        Object own = file.get("checks." + type.id() + "." + key, null);
        return own == null ? CheckFileValues.defaultValue(type, key) : own;
    }

    private static YamlConfiguration current() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set(CheckFileValues.SHORT_CONFIG_MIGRATION, true);
        file.set(CheckFileValues.RETIRED_MIGRATION, ConfigMigrations.RETIRED_DEFAULTS.length);
        return file;
    }

    /** Whatever an owner had set, every rule runs with exactly the values it had before. */
    @Test
    void gatheringTheChecksChangesNoValue() throws Exception {
        java.util.Random random = new java.util.Random(24);
        for (int round = 0; round < 150; round++) {
            YamlConfiguration file = current();
            double share = random.nextDouble();
            boolean allOff = random.nextInt(4) == 0;
            for (CheckType type : CheckType.values()) {
                for (String key : CheckFileValues.KEYS) {
                    Object standard = CheckFileValues.defaultValue(type, key);
                    if (random.nextDouble() < share) {
                        file.set("checks." + type.id() + "." + key, standard instanceof Boolean
                                ? (Object) (!allOff && random.nextBoolean())
                                : standard instanceof Integer ? (Object) random.nextInt(30)
                                : (Object) (random.nextInt(30) / 10.0D));
                    }
                }
            }
            YamlConfiguration old = new YamlConfiguration();
            old.loadFromString(file.saveToString());
            assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
            YamlConfiguration saved = new YamlConfiguration();
            saved.loadFromString(file.saveToString());
            for (CheckType type : CheckType.values()) {
                assertFalse(saved.isSet("checks." + type.id()), type.id());
                for (String key : CheckFileValues.KEYS) {
                    Object was = before(old, type, key);
                    Object is = CheckFileValues.value(saved, type, key);
                    assertTrue(CheckFileValues.same(is, was), type.id() + "." + key + " was " + was + ", is " + is);
                }
            }
            assertEquals(java.util.Collections.emptyList(),
                    CheckFileValues.unknown(saved.contains("checks") ? saved.getConfigurationSection("checks")
                            : saved.createSection("checks")));
            assertFalse(CheckFileValues.migrate(saved, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        }
    }

    @Test
    void aCheckIsOffOnlyIfAllItsRulesWere() throws Exception {
        YamlConfiguration file = current();
        for (CheckType rule : Check.WALL.signs()) {
            file.set("checks." + rule.id() + ".enabled", false);
        }
        file.set("checks.ReachA.enabled", false);
        CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { });
        assertEquals(java.util.Arrays.asList("Reach.rules.A.enabled = false", "Reach.rules.B.enabled = true",
                        "Reach.rules.MisplaceB.enabled = true", "Wall.enabled = false"),
                left(file).stream().sorted().collect(java.util.stream.Collectors.toList()));
    }

    /** An old name pasted in later still works; a value the rule already has wins. */
    @Test
    void anOldNameMovesAtAnyTime() throws Exception {
        YamlConfiguration file = current();
        file.set(CheckFileValues.MERGE_MIGRATION, true);
        file.set("checks.MisplaceA.margin", 0.5D);
        file.set("checks.ReachA.margin", 0.1D);
        file.set("checks.Reach.rules.A.margin", 0.2D);
        List<String> log = new ArrayList<>();
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, log::add));
        assertEquals(0.5D, CheckFileValues.value(file, CheckType.MISPLACE_A, "margin"));
        assertEquals(0.2D, CheckFileValues.value(file, CheckType.REACH_A, "margin"));
        assertTrue(log.contains("config.yml: checks.MisplaceA is now checks.Reach.rules.MisplaceA"), log.toString());
    }

    @Test
    void aSwitchedOffCheckKeepsItsRulesAndOneCanBeTurnedOnAlone() {
        YamlConfiguration file = new YamlConfiguration();
        CheckFileValues.set(file, CheckType.WALL_B, "enabled", false);
        CheckFileValues.setCheck(file, Check.WALL, "enabled", false);
        for (CheckType rule : Check.WALL.signs()) {
            assertEquals(false, CheckFileValues.value(file, rule, "enabled"));
        }
        CheckFileValues.setCheck(file, Check.WALL, "enabled", true);
        assertEquals(java.util.Collections.singletonList("Wall.rules.B.enabled = false"), left(file));
        CheckFileValues.setCheck(file, Check.WALL, "enabled", false);
        CheckFileValues.set(file, CheckType.WALL_C, "enabled", true);
        for (CheckType rule : Check.WALL.signs()) {
            assertEquals(rule == CheckType.WALL_C, CheckFileValues.value(file, rule, "enabled"), rule.id());
        }
        // The last rule goes off too, then the whole check on: all of its rules, not none.
        CheckFileValues.set(file, CheckType.WALL_C, "enabled", false);
        CheckFileValues.setCheck(file, Check.WALL, "enabled", true);
        assertTrue(left(file).isEmpty(), left(file).toString());
    }

    @Test
    void aBanVlForACheckLeavesItsSilentRulesSilent() {
        YamlConfiguration file = new YamlConfiguration();
        for (Check check : Check.values()) {
            CheckFileValues.setCheck(file, check, "ban-vl", 7);
            CheckFileValues.setCheck(file, check, "ban-weight", 9.0D);
        }
        int silent = 0;
        for (CheckType rule : CheckType.values()) {
            boolean bans = (Integer) CheckFileValues.defaultValue(rule, "ban-vl") > 0;
            silent += bans ? 0 : 1;
            assertEquals(bans ? 7 : 0, CheckFileValues.value(file, rule, "ban-vl"), rule.id());
            if ((Double) CheckFileValues.defaultValue(rule, "ban-weight") == 0.0D) {
                assertEquals(0.0D, CheckFileValues.value(file, rule, "ban-weight"), rule.id());
            }
        }
        assertTrue(silent > 0);
        // A rule's own value wins, also when it is the default the check's value replaced.
        Object standard = CheckFileValues.defaultValue(CheckType.REACH_A, "ban-vl");
        CheckFileValues.set(file, CheckType.REACH_A, "ban-vl", standard);
        assertEquals(standard, CheckFileValues.value(file, CheckType.REACH_A, "ban-vl"));
        CheckFileValues.setCheck(file, Check.REACH, "ban-vl", null);
        assertEquals(standard, CheckFileValues.value(file, CheckType.REACH_B, "ban-vl"));
    }

    @Test
    void mistakesAreNamed() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("checks.reach.enabled", false);
        file.set("checks.reachb.enabled", false);
        file.set("checks.Aim.margin", 1);
        file.set("checks.Wall.rules.Z.margin", 1);
        file.set("checks.Wall.rules.A.margins", 1);
        file.set("checks.Fly.enabled", false);
        List<String> problems = CheckFileValues.unknown(file.getConfigurationSection("checks"));
        assertEquals(6, problems.size(), problems.toString());
        assertTrue(problems.contains("checks.reach is not a check (did you mean Reach?)"), problems.toString());
        assertTrue(problems.contains("checks.reachb is not a check (did you mean checks.Reach.rules.B?)"));
        assertTrue(problems.contains("checks.Aim.margin belongs to a rule (checks.Aim.rules.<rule>.margin)"));
        assertTrue(problems.get(3).startsWith("checks.Wall.rules.Z is not a rule (A, B"), problems.toString());
    }

    @Test
    void theFileIsCopiedOnceBeforeTheMove(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path target = dir.resolve("config.yml");
        java.nio.file.Files.write(target, "checks:\n  ReachA:\n    alerts: false # mine\n".getBytes(StandardCharsets.UTF_8));
        YamlConfiguration file = YamlConfiguration.loadConfiguration(target.toFile());
        CheckFileValues.backupBeforeMerge(file, target.toFile(), s -> { });
        java.nio.file.Path copy = dir.resolve(CheckFileValues.BACKUP);
        assertTrue(new String(java.nio.file.Files.readAllBytes(copy), StandardCharsets.UTF_8).contains("# mine"));
        java.nio.file.Files.write(target, "checks: {}\n".getBytes(StandardCharsets.UTF_8));
        CheckFileValues.backupBeforeMerge(file, target.toFile(), s -> { });
        assertTrue(new String(java.nio.file.Files.readAllBytes(copy), StandardCharsets.UTF_8).contains("# mine"));
    }

    @Test
    void aFileWrittenForTheMergedChecksIsNotCopied(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        java.nio.file.Path target = dir.resolve("config.yml");
        java.nio.file.Files.write(target, "checks:\n  Reach:\n    alerts: false\n".getBytes(StandardCharsets.UTF_8));
        YamlConfiguration file = YamlConfiguration.loadConfiguration(target.toFile());
        List<String> said = new java.util.ArrayList<>();
        CheckFileValues.backupBeforeMerge(file, target.toFile(), said::add);
        assertTrue(said.isEmpty(), said.toString());
        assertTrue(!java.nio.file.Files.exists(dir.resolve(CheckFileValues.BACKUP)));
    }

    /** TriggerBot came out of KillAura: an owner's values for those rules, and for the whole check, hold as before. */
    @Test
    void killAurasValuesFollowItsTriggerbotRules() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("checks.KillAura.alerts", false);
        file.set("checks.KillAura.rules.I.margin", 6.0D);
        file.set("checks.KillAura.rules.A.margin", 1.0D);
        file.set("checks.KillAuraP.enabled", false);
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        assertEquals(6.0D, CheckFileValues.value(file, CheckType.TRIGGERBOT_A, "margin"));
        assertEquals(false, CheckFileValues.value(file, CheckType.TRIGGERBOT_C, "enabled"));
        assertEquals(false, CheckFileValues.value(file, CheckType.TRIGGERBOT_B, "alerts"));
        assertEquals(1.0D, CheckFileValues.value(file, CheckType.KILLAURA_A, "margin"));
        assertTrue(CheckFileValues.unknown(file.getConfigurationSection("checks")).isEmpty());
        // Once: TriggerBot turned back on stays on.
        CheckFileValues.setCheck(file, Check.TRIGGERBOT, "alerts", true);
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        assertEquals(true, CheckFileValues.value(file, CheckType.TRIGGERBOT_B, "alerts"));
    }

    /** One switch and one ban number for a rule reach all its signs; a sign set apart stays so until the rule is set. */
    @Test
    void aRulesSignsFollowIt() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("checks.Wall.rules.A.enabled", false);
        file.set("checks.Wall.rules.A.ban-vl", 3);
        file.set("checks.Wall.rules.D.enabled", true);
        assertEquals(false, CheckFileValues.value(file, CheckType.WALL_C, "enabled"));
        assertEquals(3, CheckFileValues.value(file, CheckType.WALL_C, "ban-vl"));
        assertEquals(true, CheckFileValues.value(file, CheckType.WALL_D, "enabled"));
        assertEquals(true, CheckFileValues.value(file, CheckType.WALL_E, "enabled"));
        CheckFileValues.setRule(file, CheckType.WALL_A, "enabled", false);
        assertEquals(false, CheckFileValues.value(file, CheckType.WALL_D, "enabled"));
        CheckFileValues.setRule(file, CheckType.WALL_A, "enabled", true);
        CheckFileValues.setRule(file, CheckType.WALL_A, "ban-vl", CheckFileValues.defaultValue(CheckType.WALL_A, "ban-vl"));
        assertTrue(left(file).isEmpty(), left(file).toString());
    }

    /** Off is off for every sign and on brings back the defaults, whatever the rule itself does by default. */
    @Test
    void everyRulesSwitchesReachItsSigns() {
        for (CheckType rule : RuleGroups.leads()) {
            for (String key : CheckFileValues.SWITCHES) {
                YamlConfiguration file = new YamlConfiguration();
                CheckFileValues.setRule(file, rule, key, false);
                assertEquals(false, CheckFileValues.value(file, rule, key), rule.id() + "." + key);
                for (CheckType sign : RuleGroups.others(rule)) {
                    assertEquals(false, CheckFileValues.value(file, sign, key), sign.id() + "." + key);
                }
                CheckFileValues.setRule(file, rule, key, true);
                for (CheckType sign : RuleGroups.others(rule)) {
                    assertEquals(CheckFileValues.defaultValue(sign, key), CheckFileValues.value(file, sign, key),
                            sign.id() + "." + key);
                }
            }
        }
    }

    /** A file from before rules were grouped: rules that came to another check and signs run with what they had. */
    @Test
    void groupedRulesKeepWhatTheyRanWith() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        file.set("checks.KillAura.enabled", false);
        file.set("checks.KillAura.rules.AutoBlockA.margin", 4.0D);
        file.set("checks.AutoItem.ban-vl", 9);
        file.set("checks.HitTiming.alerts", false);
        file.set("checks.Wall.rules.A.enabled", false);
        assertTrue(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
        for (CheckType type : CheckType.values()) {
            boolean killAura = Check.of(type) == Check.KILLAURA || Check.of(type) == Check.TRIGGERBOT
                    || type.family().equals("AutoBlock") || type.family().equals("CrystalAura")
                    || type.family().equals("AnchorAura") || type == CheckType.BADPACKETS_G;
            assertEquals(!killAura && type != CheckType.WALL_A && (Boolean) CheckFileValues.defaultValue(type, "enabled"),
                    CheckFileValues.value(file, type, "enabled"), type.id());
            assertEquals(Check.of(type) != Check.HITTIMING && !type.family().equals("BlockHit")
                            && (Boolean) CheckFileValues.defaultValue(type, "alerts"),
                    CheckFileValues.value(file, type, "alerts"), type.id());
        }
        assertEquals(4.0D, CheckFileValues.value(file, CheckType.AUTOBLOCK_A, "margin"));
        assertEquals(CheckFileValues.defaultValue(CheckType.AUTOTOTEM_A, "ban-vl"),
                CheckFileValues.value(file, CheckType.AUTOTOTEM_A, "ban-vl"));
        assertTrue(CheckFileValues.unknown(file.getConfigurationSection("checks")).isEmpty());
        assertFalse(CheckFileValues.migrate(file, ConfigMigrations.RETIRED_DEFAULTS, s -> { }));
    }
}
