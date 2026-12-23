package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Every place a check is registered (CheckType, config.yml, ConfigMigrations, the menu) agrees. Each test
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
        // Defaults live in code only (CheckConfig.defaultSettings, CheckDefaults, BanRules); config.yml
        // holds the owner's own changes (CheckFileValues), so a later default change reaches every server.
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Object> e : checks.entrySet()) {
            problems.add(e.getKey() + ": " + e.getValue());
        }
        none("config.yml ships per-check values (put defaults in code)", problems);
    }

    @Test
    void retiredDefaultsDifferFromCurrentDefaults() throws Exception {
        Object[][] retired = ConfigMigrations.RETIRED_DEFAULTS;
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
    void everyCheckHasOneMenuTileAndEveryRuleAText() throws Exception {
        List<Object> tiles = new ArrayList<>();
        for (Object category : this.<List<?>>staticField(menuClass("Category"), "CATEGORIES")) {
            for (Object tile : ((Map<?, ?>) field(category, "tiles")).values()) {
                tiles.add(field(tile, "check"));
            }
        }
        Map<CheckType, String> ruleText = staticField(menuClass("MenuTexts"), "CHECK_TEXT");
        List<String> problems = new ArrayList<>();
        for (Check check : Check.values()) {
            if (java.util.Collections.frequency(tiles, check) != 1) {
                problems.add(check.label() + ": not exactly one Tile in CATEGORIES");
            }
        }
        for (CheckType t : CheckType.values()) {
            if (!ruleText.containsKey(t)) {
                problems.add(t.id() + ": no CHECK_TEXT");
            }
        }
        none("menu", problems);
    }

    /** Gradle runs this from the module; IDEs may run it from the repository root. */
    private static Path root() {
        Path here = Paths.get("").toAbsolutePath();
        while (here != null && !Files.isRegularFile(here.resolve("STATUS.md"))) {
            here = here.getParent();
        }
        assertTrue(here != null, "Repository STATUS.md not found");
        return here;
    }

    @Test
    void everyCheckHasStatusRow() throws Exception {
        Set<String> rows = new TreeSet<>();
        Pattern range = Pattern.compile("([A-Za-z]+)([A-Z])-([A-Z])");
        for (String line : Files.readAllLines(root().resolve("STATUS.md"), StandardCharsets.UTF_8)) {
            if (!line.startsWith("|")) continue;
            int end = line.indexOf('|', 1);
            if (end < 0) continue;
            for (String item : line.substring(1, end).split(",")) {
                String cell = item.trim();
                Matcher m = range.matcher(cell);
                if (m.matches()) {
                    for (char c = m.group(2).charAt(0); c <= m.group(3).charAt(0); c++) {
                        rows.add(m.group(1) + c);
                    }
                } else {
                    rows.add(cell);
                }
            }
        }
        List<String> problems = new ArrayList<>();
        for (CheckType t : CheckType.values()) {
            if (!rows.contains(t.id())) problems.add(t.id());
        }
        none("STATUS.md missing check rows", problems);
    }

    @Test
    void everyRuleStandsUnderItsCheckInTheDocs() throws Exception {
        List<String> problems = new ArrayList<>();
        Map<String, String> rows = new java.util.HashMap<>();
        for (String line : Files.readAllLines(root().resolve("docs/CHECKS.md"), StandardCharsets.UTF_8)) {
            String[] cells = line.split("\\|");
            if (cells.length == 4) {
                rows.put(cells[1].trim(), cells[3]);
            }
        }
        for (CheckType t : CheckType.values()) {
            String row = rows.get(Check.of(t).label());
            if (row == null || !Pattern.compile("\\b" + t.id() + "\\b").matcher(row).find()) {
                problems.add(t.id() + ": not in the row of " + Check.of(t).label());
            }
        }
        none("docs/CHECKS.md", problems);
    }

    private static String docFamily(String family) {
        switch (family) {
            case "Reach": case "Hitbox": return "reach-hitbox";
            case "Backtrack": case "FakeLag": case "Blink": return "backtrack-fakelag";
            case "KnockbackDelay": return "knockback-delay";
            case "KnockbackDisplace": return "knockback-displace";
            case "InvMove": case "InventoryWalk": case "AutoArmor": case "Inventory": return "inventory";
            default: return family.toLowerCase(Locale.ROOT);
        }
    }

    @Test
    void everyCheckIsMentionedInItsFamilyDocumentation() throws Exception {
        Path directory = root().resolve("docs/checks");
        Map<String, String> docs = new java.util.HashMap<>();
        List<String> problems = new ArrayList<>();
        for (CheckType t : CheckType.values()) {
            String file = docFamily(t.family()) + ".md";
            if (!docs.containsKey(file)) {
                Path path = directory.resolve(file);
                docs.put(file, Files.isRegularFile(path)
                        ? new String(Files.readAllBytes(path), StandardCharsets.UTF_8) : "");
            }
            if (!Pattern.compile("\\b" + Pattern.quote(t.id()) + "\\b").matcher(docs.get(file)).find()) {
                problems.add(t.id() + ": " + file);
            }
        }
        none("docs/checks missing check IDs", problems);
    }

    private static Class<?> menuClass(String name) throws ClassNotFoundException {
        return Class.forName("com.rajozost.anticheat.spigot.menu." + name);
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
