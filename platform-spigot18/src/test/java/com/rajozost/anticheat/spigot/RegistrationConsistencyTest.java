package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Every place a check is registered (CheckType, CheckConfig.defaultSettings, config.yml, CheckService's ban lists and
 * migrations, the menu) agrees. Each test lists every mismatch at once.
 */
class RegistrationConsistencyTest {

    private static Map<String, Object> checks;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void readConfig() throws Exception {
        try (InputStream in = RegistrationConsistencyTest.class.getResourceAsStream("/config.yml")) {
            Map<String, Object> root = new Yaml().load(in);
            checks = (Map<String, Object>) root.get("checks");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(CheckType type) {
        Object s = checks.get(type.id());
        return s instanceof Map ? (Map<String, Object>) s : null;
    }

    private static double number(Object o) {
        return ((Number) o).doubleValue();
    }

    private static void none(String what, Collection<String> problems) {
        assertTrue(problems.isEmpty(), what + ":\n  " + String.join("\n  ", problems));
    }

    @Test
    void configSectionsNameRealChecks() {
        Set<String> ids = new TreeSet<>();
        for (CheckType t : CheckType.values()) {
            ids.add(t.id());
        }
        List<String> problems = new ArrayList<>();
        for (String key : checks.keySet()) {
            if (!ids.contains(key)) {
                problems.add(key);
            }
        }
        none("config.yml sections without a CheckType", problems);
    }

    @Test
    void configMatchesDefaultSettings() {
        List<String> problems = new ArrayList<>();
        for (CheckType t : CheckType.values()) {
            Map<String, Object> s = section(t);
            if (s == null) {
                problems.add(t.id() + ": no section");
                continue;
            }
            CheckSettings d = CheckConfig.defaultSettings(t);
            compare(problems, t, "enabled", s.get("enabled"), d.enabled);
            compare(problems, t, "alerts", s.get("alerts"), d.alerts);
            compare(problems, t, "threshold", s.get("threshold"), d.threshold);
            compare(problems, t, "decay", s.get("decay"), d.decay);
            compare(problems, t, "margin", s.get("margin"), d.margin);
        }
        none("config.yml differs from CheckConfig.defaultSettings", problems);
    }

    private static void compare(List<String> problems, CheckType t, String key, Object yml, Object def) {
        if (yml == null) {
            problems.add(t.id() + "." + key + ": missing (default " + def + ")");
        } else if (def instanceof Double ? number(yml) != (Double) def : !def.equals(yml)) {
            problems.add(t.id() + "." + key + ": config.yml " + yml + ", default " + def);
        }
    }

    @Test
    void noBanChecksHaveNoBanInConfig() throws Exception {
        Set<CheckType> noBan = EnumSet.noneOf(CheckType.class);
        noBan.addAll(staticField(CheckService.class, "NO_BAN"));
        noBan.addAll(staticField(CheckService.class, "LOG_ONLY"));
        List<String> problems = new ArrayList<>();
        for (CheckType t : noBan) {
            Map<String, Object> s = section(t);
            if (s == null) {
                continue;
            }
            for (String key : new String[]{"ban-vl", "ban-weight"}) {
                Object v = s.get(key);
                if (v != null && number(v) != 0.0D) {
                    problems.add(t.id() + "." + key + " = " + v);
                }
            }
        }
        none("checks without a ban by default have a ban in config.yml", problems);
    }

    @Test
    void retiredDefaultsDifferFromCurrentDefaults() throws Exception {
        Object[][] retired = staticField(CheckService.class, "RETIRED_DEFAULTS");
        List<String> problems = new ArrayList<>();
        for (Object[] r : retired) {
            CheckType t = (CheckType) r[0];
            String key = (String) r[1];
            Map<String, Object> s = section(t);
            Object shipped = s == null ? null : s.get(key);
            if (shipped != null && same(shipped, r[2])) {
                problems.add(t.id() + "." + key + ": config.yml still ships the retired value " + r[2]);
            }
            if (r.length > 3 && shipped != null && !same(shipped, r[3])) {
                problems.add(t.id() + "." + key + ": migrates to " + r[3] + " but config.yml ships " + shipped);
            }
            if (r.length == 3) {
                CheckSettings d = CheckConfig.defaultSettings(t);
                double now = key.equals("threshold") ? d.threshold : key.equals("decay") ? d.decay : d.margin;
                if (now == (Double) r[2]) {
                    problems.add(t.id() + "." + key + ": retired value " + r[2] + " is the current default");
                }
            }
        }
        none("RETIRED_DEFAULTS", problems);
    }

    private static boolean same(Object yml, Object value) {
        return value instanceof Boolean ? value.equals(yml) : number(yml) == number(value);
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
