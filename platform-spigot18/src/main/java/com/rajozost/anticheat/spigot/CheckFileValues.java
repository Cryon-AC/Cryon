package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RenamedRules;
import com.rajozost.anticheat.core.punish.BanRules;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The check values in {@code config.yml}. {@code checks.<check>.<key>} ({@link #COMMON_KEYS}) counts for every rule of
 * a {@link Check}, {@code checks.<check>.rules.<rule>.<key>} ({@link #KEYS}) for one rule:
 * <ul>
 * <li>{@link #SWITCHES}: a check that is off is off for all its rules; one that is on leaves each rule its own
 * switch.</li>
 * <li>The other common keys: a rule's own value wins, then the check's. A rule that never bans by default is not given
 * the check's {@code ban-vl}/{@code ban-weight}; only its own value makes it ban.</li>
 * </ul>
 * The file holds only what the owner changed: a key it leaves out takes {@link #defaultValue}, so a default changed in
 * a later build reaches every server that did not set the key itself. Writers go through {@link #set} and
 * {@link #setCheck}, which leave a default value out of the file.
 */
final class CheckFileValues {

    /** Every key of a rule, in the order {@link #set} callers and the old long config.yml wrote them. */
    static final String[] KEYS = {"enabled", "alerts", "threshold", "decay", "margin", "mitigate", "ban-vl",
            "ban-weight", "setback-vl"};

    /** The on/off keys. */
    static final List<String> SWITCHES = Arrays.asList("enabled", "alerts", "mitigate");

    /** The keys that can be set for a whole check. */
    static final List<String> COMMON_KEYS = Arrays.asList("enabled", "alerts", "mitigate", "ban-vl", "ban-weight",
            "setback-vl");

    /** Checks taken out of the plugin (the IDs are never reused): {@link #migrate} removes their old values. */
    static final String[] REMOVED_CHECKS = {"BacktrackD", "BacktrackG", "CombatScoreA", "AimJ", "AimO", "AimA", "AimB",
            "AimC", "AimD", "AimE", "AimF", "AimG", "AimI", "AimK", "AimL", "AimN", "AutoClickerB",
            "AutoClickerF",
            "AutoPotA", "AutoRespawnA", "BlinkA", "BlinkC", "CriticalsA", "CriticalsB",
            "CriticalsE", "FakeLagB", "FastBowA", "FastEatA", "FastLadderA", "FlyA", "FlyB",
            "HitboxC", "KeepSprint", "KeepSprintA", "KeepSprintB", "KillAuraB", "KillAuraF", "KillAuraK",
            "KillAuraN", "KnockbackDelayA",
            "KnockbackDisplaceA", "KnockbackDisplaceB", "LagScoreA", "NoSlow", "NoSlowA", "NoSlowB", "RegenA", "ScaffoldG", "ShiftA",
            "SpeedA", "SpeedB", "SpeedC", "SprintA", "SprintB", "SprintC", "StepA", "StepB", "TimerC", "TowerA",
            "VelocityA", "VelocityB",
            "VelocityC", "VelocityD", "VelocityF", "VelocityH", "VelocityJ", "WTapC"};

    /** Settings of features that no longer exist (the first last-hit trap, the proxy plugin, the Discord webhook). */
    static final String[] REMOVED_SETTINGS = {"guard-clone", "blinkg-proxy", "discord", "alts.discord",
            "mitigation.setback-newer-clients", "checks.Backtrack.rules.G", "checks.AutoClicker.rules.B",
            "checks.KillAura.rules.KnockbackDisplaceB", "migrations.knockback-displace-off"};

    /** Set once a config.yml listing every check with its defaults (before 2026-12-16) has been cut down. */
    static final String SHORT_CONFIG_MIGRATION = "migrations.short-config";

    /** Set once the values of a config.yml with one section per old check ID were gathered under the checks. */
    static final String MERGE_MIGRATION = "migrations.merged-checks";

    /** Set once what the owner had set for the whole of KillAura was copied to TriggerBot, which came out of it. */
    static final String TRIGGERBOT_MIGRATION = "migrations.triggerbot-split";

    private CheckFileValues() {
    }

    static String path(CheckType type, String key) {
        return rulePath(type) + "." + key;
    }

    private static String rulePath(CheckType type) {
        return "checks." + Check.of(type).label() + ".rules." + Check.rule(type);
    }

    static String path(Check check, String key) {
        return "checks." + check.label() + "." + key;
    }

    /** The value a rule runs with when config.yml leaves {@code key} out. */
    static Object defaultValue(CheckType type, String key) {
        CheckSettings d = CheckConfig.defaultSettings(type);
        switch (key) {
            case "enabled":
                return d.enabled;
            case "alerts":
                return d.alerts;
            case "threshold":
                return d.threshold;
            case "decay":
                return d.decay;
            case "margin":
                return d.margin;
            case "mitigate":
                return type.rule().mitigates;
            case "ban-vl":
                return type.rule().bans ? BanRules.defaultBanVl(type) : 0;
            case "ban-weight":
                return type.rule().bans ? BanRules.defaultWeight(type) : 0.0D;
            case "setback-vl":
                return Punishments.DEFAULT_SETBACK_VL;
            default:
                throw new IllegalArgumentException("not a per-check key: " + key);
        }
    }

    /** True if a value read from YAML (Integer, Double, Boolean) equals {@code value}; 20 and 20.0 are the same. */
    static boolean same(Object yml, Object value) {
        if (yml instanceof Number && value instanceof Number) {
            return ((Number) yml).doubleValue() == ((Number) value).doubleValue();
        }
        return yml != null && yml.equals(value);
    }

    /** The value {@code type} runs with: its own, its check's or the default (see the class comment). */
    static Object value(ConfigurationSection file, CheckType type, String key) {
        if (SWITCHES.contains(key) && switchedOff(file, Check.of(type), key)) {
            return false;
        }
        return read(file, path(type, key), inherited(file, type, key));
    }

    private static Object read(ConfigurationSection file, String path, Object fallback) {
        if (fallback instanceof Boolean) {
            return file.getBoolean(path, (Boolean) fallback);
        }
        return fallback instanceof Integer ? (Object) file.getInt(path, (Integer) fallback)
                : (Object) file.getDouble(path, (Double) fallback);
    }

    private static boolean switchedOff(ConfigurationSection file, Check check, String key) {
        return !file.getBoolean(path(check, key), true);
    }

    /** What {@code type} takes when it has no value of its own (a check's switch is judged apart). */
    private static Object inherited(ConfigurationSection file, CheckType type, String key) {
        Object standard = defaultValue(type, key);
        if (!COMMON_KEYS.contains(key) || SWITCHES.contains(key)
                || key.startsWith("ban-") && ((Number) standard).doubleValue() == 0.0D) {
            return standard;
        }
        return read(file, path(Check.of(type), key), standard);
    }

    /**
     * Writes one value of one rule; a value it would have anyway is left out of the file. Turning a rule on in a check
     * that is off turns the check on with only that rule.
     */
    static void set(ConfigurationSection file, CheckType type, String key, Object value) {
        Check check = Check.of(type);
        if (SWITCHES.contains(key) && switchedOff(file, check, key)) {
            if (!(Boolean) value) {
                return;
            }
            file.set(path(check, key), null);
            for (CheckType rule : check.rules()) {
                file.set(path(rule, key), (Boolean) defaultValue(rule, key) ? false : null);
            }
        }
        file.set(path(type, key), same(value, inherited(file, type, key)) ? null : value);
        prune(file, check);
    }

    /** Removes a rule's own value. */
    private static void clear(ConfigurationSection file, CheckType type, String key) {
        file.set(path(type, key), null);
        prune(file, Check.of(type));
    }

    /**
     * Writes one of the {@link #COMMON_KEYS} of a whole check; null takes every rule back to its default. A switch turned
     * on leaves the rules' own switches as they are, unless they are all off; a number replaces the rules' own.
     */
    static void setCheck(ConfigurationSection file, Check check, String key, Object value) {
        boolean flip = SWITCHES.contains(key);
        file.set(path(check, key), flip && value != null && (Boolean) value ? null : value);
        if (!flip || value == null || (Boolean) value && !any(file, check, key)) {
            for (CheckType rule : check.rules()) {
                file.set(path(rule, key), null);
            }
        }
        prune(file, check);
    }

    /** Whether a switch is on for at least one rule of {@code check}. */
    private static boolean any(ConfigurationSection file, Check check, String key) {
        for (CheckType rule : check.rules()) {
            if ((Boolean) value(file, rule, key)) {
                return true;
            }
        }
        return false;
    }

    /** Removes the sections of {@code check} that hold nothing any more. */
    private static void prune(ConfigurationSection file, Check check) {
        for (CheckType rule : check.rules()) {
            pruneSection(file, rulePath(rule));
        }
        pruneSection(file, "checks." + check.label() + ".rules");
        pruneSection(file, "checks." + check.label());
    }

    private static void pruneSection(ConfigurationSection file, String path) {
        ConfigurationSection s = file.getConfigurationSection(path);
        if (s != null && s.getKeys(false).isEmpty()) {
            file.set(path, null);
        }
    }

    /** The copy {@link #backupBeforeMerge} leaves beside config.yml. */
    static final String BACKUP = "config-before-merge.yml";

    /** Before the old check IDs' values move under the merged checks for the first time: a copy of the file as it was. */
    static void backupBeforeMerge(ConfigurationSection file, File target, Consumer<String> log) {
        ConfigurationSection old = file.getConfigurationSection("checks");
        File copy = new File(target.getParentFile(), BACKUP);
        if (file.getBoolean(MERGE_MIGRATION, false) || old == null || copy.exists() || !hasOldIds(old)) {
            return;
        }
        try {
            Files.copy(target.toPath(), copy.toPath());
            log.accept("config.yml: the checks are now " + Check.values().length + ", each made of rules. Your values"
                    + " move along; the file as it was is in " + BACKUP);
        } catch (IOException e) {
            log.accept("config.yml could not be copied to " + BACKUP + ": " + e);
        }
    }

    /** Takes out every rule value that equals the built-in default; how many there were. */
    private static int clearDefaults(ConfigurationSection file) {
        int removed = 0;
        for (CheckType type : CheckType.values()) {
            ConfigurationSection s = file.getConfigurationSection(rulePath(type));
            if (s == null) {
                continue;
            }
            for (String key : KEYS) {
                if (s.isSet(key) && same(s.get(key), defaultValue(type, key))) {
                    clear(file, type, key);
                    removed++;
                }
            }
        }
        return removed;
    }

    /** A file written by hand for this version (only merged checks under {@code checks:}) has nothing to move. */
    private static boolean hasOldIds(ConfigurationSection checks) {
        for (CheckType type : CheckType.values()) {
            if (checks.isConfigurationSection(type.id()) && Check.byName(type.id()) == null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Moves the values under an old check ID ({@code checks.ReachA.margin}) to the rule it is now
     * ({@code checks.Reach.rules.A.margin}); true if there were any. A value already set for the rule stays.
     */
    static boolean moveOldIds(ConfigurationSection file, Consumer<String> log) {
        boolean moved = false;
        for (CheckType type : CheckType.values()) {
            moved |= move(file, "checks." + type.id(), type, log);
        }
        for (Map.Entry<String, CheckType> e : RenamedRules.FORMER.entrySet()) {
            String id = e.getKey();
            int letter = id.length() - 1;
            String check = "checks." + id.substring(0, letter);
            moved |= move(file, "checks." + id, e.getValue(), log);
            moved |= move(file, check + ".rules." + id.charAt(letter), e.getValue(), log);
            pruneSection(file, check + ".rules");
            pruneSection(file, check);
        }
        return moved;
    }

    private static boolean move(ConfigurationSection file, String old, CheckType type, Consumer<String> log) {
        ConfigurationSection s = file.getConfigurationSection(old);
        if (s == null) {
            return false;
        }
        for (String key : s.getKeys(false)) {
            if (!file.isSet(path(type, key))) {
                file.set(path(type, key), s.get(key));
            }
        }
        file.set(old, null);
        prune(file, Check.of(type));
        log.accept("config.yml: " + old + " is now " + rulePath(type));
        return true;
    }

    /** What the owner set for the whole of KillAura held for its triggerbot rules too, and goes on doing so. */
    private static void splitTriggerBot(ConfigurationSection file, Consumer<String> log) {
        for (String key : COMMON_KEYS) {
            String from = path(Check.KILLAURA, key);
            String to = path(Check.TRIGGERBOT, key);
            if (file.isSet(from) && !file.isSet(to)) {
                file.set(to, file.get(from));
                log.accept("config.yml: " + to + " is " + file.get(from) + " like " + from
                        + " (TriggerBot is a check of its own now)");
            }
        }
    }

    /** What under {@code checks:} does nothing (a typo such as {@code reach:}), one message each. */
    static List<String> unknown(ConfigurationSection checks) {
        List<String> problems = new ArrayList<>();
        for (String name : checks.getKeys(false)) {
            Check check = Check.byName(name);
            if (check == null || !check.label().equals(name)) {
                CheckType rule = Check.parseRule(name);
                problems.add("checks." + name + " is not a check" + (check != null ? " (did you mean " + check.label()
                        + "?)" : rule != null ? " (did you mean " + rulePath(rule) + "?)" : ""));
                continue;
            }
            ConfigurationSection s = checks.getConfigurationSection(name);
            if (s == null) {
                problems.add("checks." + name + " is not a section");
                continue;
            }
            for (String key : s.getKeys(false)) {
                if (key.equals("rules")) {
                    unknownRules(check, s.getConfigurationSection(key), problems);
                } else if (!COMMON_KEYS.contains(key)) {
                    problems.add("checks." + name + "." + key + (Arrays.asList(KEYS).contains(key)
                            ? " belongs to a rule (checks." + name + ".rules.<rule>." + key + ")"
                            : " is not a check setting (" + String.join(", ", COMMON_KEYS) + ")"));
                }
            }
        }
        return problems;
    }

    private static void unknownRules(Check check, ConfigurationSection rules, List<String> problems) {
        String at = "checks." + check.label() + ".rules";
        if (rules == null) {
            problems.add(at + " is not a section");
            return;
        }
        List<String> names = new ArrayList<>();
        for (CheckType rule : check.rules()) {
            names.add(Check.rule(rule));
        }
        for (String name : rules.getKeys(false)) {
            ConfigurationSection s = rules.getConfigurationSection(name);
            if (!names.contains(name) || s == null) {
                problems.add(at + "." + name + " is not a rule (" + String.join(", ", names) + ")");
                continue;
            }
            for (String key : s.getKeys(false)) {
                if (!Arrays.asList(KEYS).contains(key)) {
                    problems.add(at + "." + name + "." + key + " is not a rule setting (" + String.join(", ", KEYS)
                            + ")");
                }
            }
        }
    }

    /** One switch for the check where every rule is off, instead of one per rule. */
    private static void gatherSwitches(ConfigurationSection file, Consumer<String> log) {
        for (Check check : Check.values()) {
            for (String key : SWITCHES) {
                boolean own = false;
                for (CheckType rule : check.rules()) {
                    own |= file.isSet(path(rule, key));
                }
                if (own && !any(file, check, key)) {
                    for (CheckType rule : check.rules()) {
                        file.set(path(rule, key), null);
                    }
                    file.set(path(check, key), false);
                    prune(file, check);
                    log.accept("config.yml: every rule of " + check.label() + " had " + key + " false, now "
                            + path(check, key) + " is");
                }
            }
        }
    }

    /** How many {@code retired} entries have been applied ({@link #migrate}); the list is append-only. */
    static final String RETIRED_MIGRATION = "migrations.retired-defaults";

    /**
     * Brings the per-check values of an existing config.yml up to date; true if anything changed. Once per entry
     * ({@link #RETIRED_MIGRATION} counts them): a value still at a retired default ({@code retired}: {check, key,
     * old default}) is removed, so the new default applies; an owner who sets the old value again afterwards keeps it.
     * Once ({@link #SHORT_CONFIG_MIGRATION}): every value equal to its current default is removed, so a config.yml
     * from before the short file keeps only the owner's own changes and follows later default changes. Values under an
     * old check ID move to the rule it is now ({@link #moveOldIds}); once ({@link #TRIGGERBOT_MIGRATION}) KillAura's own
     * values are copied to TriggerBot; once ({@link #MERGE_MIGRATION}) a check whose rules
     * were all off gets one switch.
     */
    static boolean migrate(ConfigurationSection file, Object[][] retired, Consumer<String> log) {
        boolean changed = moveOldIds(file, log);
        if (!file.getBoolean(TRIGGERBOT_MIGRATION, false)) {
            splitTriggerBot(file, log);
            file.set(TRIGGERBOT_MIGRATION, true);
            changed = true;
        }
        for (String id : REMOVED_CHECKS) {
            if (file.isSet("checks." + id)) {
                file.set("checks." + id, null);
                log.accept("config.yml: checks." + id + " removed, that check no longer exists (STATUS.md)");
                changed = true;
            }
        }
        for (String path : REMOVED_SETTINGS) {
            if (file.isSet(path)) {
                file.set(path, null);
                log.accept("config.yml: " + path + " removed, that setting no longer exists");
                changed = true;
            }
        }
        int applied = Math.max(0, file.getInt(RETIRED_MIGRATION, 0));
        for (int i = applied; i < retired.length; i++) {
            Object[] r = retired[i];
            if (!(r[0] instanceof CheckType)) {
                continue; // a removed check, handled above
            }
            CheckType type = (CheckType) r[0];
            String path = path(type, (String) r[1]);
            if (file.isSet(path) && same(file.get(path), r[2])) {
                clear(file, type, (String) r[1]);
                log.accept("config.yml: " + path + " was the old default " + r[2] + ", now "
                        + defaultValue(type, (String) r[1]) + " (set it again to keep the old value)");
            }
        }
        if (applied < retired.length) {
            file.set(RETIRED_MIGRATION, retired.length);
            changed = true;
        }
        if (!file.getBoolean(SHORT_CONFIG_MIGRATION, false)) {
            int removed = clearDefaults(file);
            file.set(SHORT_CONFIG_MIGRATION, true);
            changed = true;
            if (removed > 0) {
                // A new install has none: it is told nothing about a change that did not happen to it.
                log.accept("config.yml: " + removed + " check values equal to the built-in defaults removed; the"
                        + " file now holds only your own changes, and later default changes reach the rest");
            }
        }
        if (!file.getBoolean(MERGE_MIGRATION, false)) {
            gatherSwitches(file, log);
            file.set(MERGE_MIGRATION, true);
            changed = true;
        }
        return changed;
    }
}
