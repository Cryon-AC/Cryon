package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Every place a check is registered (CheckType, config.yml, CheckService's migrations, the menu) agrees. Each test
 * lists every mismatch at once.
 */
class RegistrationConsistencyTest {

    private static Map<String, Object> checks;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void readConfig() throws Exception {
        try (InputStream in = RegistrationConsistencyTest.class.getResourceAsStream("/config.yml")) {
            Map<String, Object> root = new Yaml().load(in);
            Object c = root.get("checks");
            checks = c == null ? java.util.Collections.<String, Object>emptyMap() : (Map<String, Object>) c;
        }
    }

    private static void none(String what, Collection<String> problems) {
        assertTrue(problems.isEmpty(), what + ":\n  " + String.join("\n  ", problems));
    }

    @Test
    void configShipsNoCheckValues() {
        // Defaults live in code only (CheckConfig.defaultSettings, CheckService NO_BAN/LOG_ONLY, BanRules); config.yml
        // holds the owner's own changes (CheckFileValues), so a later default change reaches every server.
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Object> e : checks.entrySet()) {
            problems.add(e.getKey() + ": " + e.getValue());
        }
        none("config.yml ships per-check values (put defaults in code)", problems);
    }

    @Test
    void retiredDefaultsDifferFromCurrentDefaults() throws Exception {
        Object[][] retired = staticField(CheckService.class, "RETIRED_DEFAULTS");
        List<String> problems = new ArrayList<>();
        List<String> removed = java.util.Arrays.asList(CheckFileValues.REMOVED_CHECKS);
        for (Object[] r : retired) {
            if (!(r[0] instanceof CheckType)) {
                if (!removed.contains(r[0])) {
                    problems.add(r[0] + ": neither a check nor in CheckFileValues.REMOVED_CHECKS");
                }
                continue;
            }
            CheckType t = (CheckType) r[0];
            String key = (String) r[1];
            if (r.length != 3) {
                problems.add(t.id() + "." + key + ": {check, key, old default} expected");
            } else if (CheckFileValues.same(r[2], CheckFileValues.defaultValue(t, key))) {
                problems.add(t.id() + "." + key + ": retired value " + r[2] + " is the current default");
            }
        }
        none("RETIRED_DEFAULTS", problems);
    }

    @Test
    void everyFamilyHasMenuTileAndText() throws Exception {
        Set<String> tiles = new TreeSet<>();
        for (Object category : this.<List<?>>staticField(CheckMenu.class, "CATEGORIES")) {
            for (Object tile : ((Map<?, ?>) field(category, "tiles")).values()) {
                tiles.add((String) field(tile, "family"));
            }
        }
        Map<String, String> familyText = staticField(CheckMenu.class, "FAMILY_TEXT");
        Map<CheckType, String> checkText = staticField(CheckMenu.class, "CHECK_TEXT");
        List<String> problems = new ArrayList<>();
        Set<String> families = new TreeSet<>();
        for (CheckType t : CheckType.values()) {
            families.add(t.family());
            if (!checkText.containsKey(t)) {
                problems.add(t.id() + ": no CHECK_TEXT");
            }
        }
        for (String f : families) {
            if (!tiles.contains(f)) {
                problems.add(f + ": no Tile in CATEGORIES");
            }
            if (!familyText.containsKey(f)) {
                problems.add(f + ": no FAMILY_TEXT");
            }
        }
        none("menu", problems);
    }

    @SuppressWarnings("unchecked")
    private static <T> T staticField(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(null);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }
}
