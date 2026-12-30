package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanRules;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code checks:} and the auto-ban rules of config.yml, as network threads read them: immutable values, replaced as a
 * whole. Changed on the main thread by commands, the menu and a reload.
 */
public final class RuleSettings {

    private final JavaPlugin plugin;
    private final ConfigFile file;
    /** The auto-ban counts start again when what they count changes. */
    private final Runnable banRulesChanged;
    private volatile CheckConfig config = CheckConfig.defaults();
    private volatile Punishments punishments = Punishments.defaults();
    private volatile BanRules banRules = BanRules.DEFAULT;

    RuleSettings(JavaPlugin plugin, ConfigFile file, Runnable banRulesChanged) {
        this.plugin = plugin;
        this.file = file;
        this.banRulesChanged = banRulesChanged;
    }

    /** Applies the file's values. */
    void read(FileConfiguration values) {
        BanRules.Mode mode = BanRules.Mode.parse(values.getString("punishment.mode", "simple"));
        if (mode == null) {
            plugin.getLogger().warning("punishment.mode must be simple or advanced; using simple.");
            mode = BanRules.Mode.SIMPLE;
        }
        BanRules nextRules = BanRules.DEFAULT.withMode(mode)
                .withCountFlags(values.getBoolean("punishment.simple.count-flags", false))
                .withScoring(values.getDouble("punishment.advanced.ban-score", BanRules.DEFAULT_BAN_SCORE),
                        values.getDouble("punishment.advanced.half-life-minutes", BanRules.DEFAULT_HALF_LIFE_MINUTES),
                        values.getDouble("punishment.advanced.flag-factor", BanRules.DEFAULT_FLAG_FACTOR),
                        values.getDouble("punishment.advanced.combo-bonus", BanRules.DEFAULT_COMBO_BONUS),
                        values.getLong("punishment.memory-minutes", BanRules.DEFAULT_MEMORY_MINUTES));
        readChecks(values, nextRules);
    }

    /** Writes the {@link ClaudeConfig} preset's checks and auto-ban into {@code values}; {@link #read} applies them. */
    static void writeClaudeConfig(FileConfiguration file) {
        for (CheckType type : CheckType.values()) {
            writeSettings(file, type, ClaudeConfig.settings(type));
            CheckFileValues.set(file, type, "ban-vl", ClaudeConfig.banVl(type));
            CheckFileValues.set(file, type, "ban-weight", BanRules.defaultWeight(type));
        }
        BanRules r = ClaudeConfig.banRules();
        file.set("punishment.mode", "advanced");
        file.set("punishment.simple.count-flags", r.countFlags);
        file.set("punishment.advanced.ban-score", r.banScore);
        file.set("punishment.advanced.half-life-minutes", r.halfLifeMinutes);
        file.set("punishment.advanced.flag-factor", r.flagFactor);
        file.set("punishment.advanced.combo-bonus", r.comboBonus);
        file.set("punishment.memory-minutes", r.memoryMinutes);
        List<Long> steps = new ArrayList<>();
        for (long m : ClaudeConfig.ESCALATION) {
            steps.add(m);
        }
        file.set("punishment.escalation", steps);
    }

    public CheckConfig config() {
        return config;
    }

    /** Toggles a check's {@code enabled} flag, saves {@code config.yml} and applies it. Returns the new state. */
    boolean toggle(CheckType type) {
        boolean value = !config.get(type).enabled;
        setEnabled(type, value, "command");
        return value;
    }

    /** Sets a check's {@code enabled} flag, saves {@code config.yml} and applies it. */
    public void setEnabled(CheckType type, boolean value, String actor) {
        update(type, config.get(type).withEnabled(value), actor);
    }

    /** Sets whether a check raises chat alerts (violations are always logged), saves and applies it. */
    public void setAlerts(CheckType type, boolean value, String actor) {
        update(type, config.get(type).withAlerts(value), actor);
    }

    /** Replaces all settings of one check, saves {@code config.yml} and applies them (immutable swap). */
    public void update(CheckType type, CheckSettings value, String actor) {
        writeSettings(file.values(), type, value);
        file.save();
        config = config.with(type, value);
        plugin.getLogger().info(actor + " changed " + Check.label(type) + ": " + value);
    }

    /** Replaces the settings of several checks with one save of {@code config.yml} (menu bulk actions). */
    public void updateAll(Map<CheckType, CheckSettings> values, String actor) {
        FileConfiguration target = file.values();
        CheckConfig next = config;
        for (Map.Entry<CheckType, CheckSettings> e : values.entrySet()) {
            writeSettings(target, e.getKey(), e.getValue());
            next = next.with(e.getKey(), e.getValue());
        }
        file.save();
        config = next;
        plugin.getLogger().info(actor + " changed " + values.size() + " checks at once");
    }

    public Punishments punishments() {
        return punishments;
    }

    /** Sets whether a confirmed violation of {@code type} cancels hits or sets back ({@link Punishments#kind}). */
    public void setMitigate(CheckType type, boolean value, String actor) {
        CheckFileValues.set(file.values(), type, "mitigate", value);
        file.save();
        punishments = punishments.withMitigate(type, value);
        plugin.getLogger().info(actor + " set " + Check.label(type) + " mitigate " + onOff(value));
    }

    /**
     * Sets one of {@link CheckFileValues#COMMON_KEYS} for a whole check ({@code checks.<check>.<key>}); null takes its
     * rules back to their defaults. Saves and applies it.
     */
    public void setCheck(Check check, String key, Object value, String actor) {
        setChecks(java.util.Collections.singletonList(check), key, value, actor);
    }

    /** {@link #setCheck} for several checks with one save. */
    public void setChecks(List<Check> all, String key, Object value, String actor) {
        StringBuilder names = new StringBuilder();
        for (Check check : all) {
            CheckFileValues.setCheck(file.values(), check, key, value);
            names.append(names.length() == 0 ? "" : ", ").append(check.label());
        }
        file.save();
        readChecks(file.values(), banRules);
        plugin.getLogger().info(actor + " set " + names + " " + key + " "
                + (value == null ? "default" : String.valueOf(value)));
    }

    /** Whether {@code rule} has a ban VL of its own by default; the others never ban unless the owner sets one. */
    public static boolean bansByDefault(CheckType rule) {
        return (Integer) CheckFileValues.defaultValue(rule, "ban-vl") > 0;
    }

    /** Whether at least one rule of {@code check} runs. */
    public boolean enabled(Check check) {
        CheckConfig cfg = config;
        for (CheckType rule : check.rules()) {
            if (cfg.get(rule).enabled) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code rule} still runs and can lead to a ban. */
    boolean bans(CheckType rule) {
        return config.get(rule).enabled && banRules.bans(rule);
    }

    /** Auto-ban rules (mode, ban-vl and weight per check, score); read on network threads. */
    public BanRules banRules() {
        return banRules;
    }

    /** Simple mode: the count of {@code type} (confirmed or flags) before auto-ban (0 = never). */
    public void setBanVl(CheckType type, int value, String actor) {
        value = Math.max(0, value);
        CheckFileValues.set(file.values(), type, "ban-vl", value);
        file.save();
        banRules = banRules.withBanVl(type, value);
        plugin.getLogger().info(actor + " set " + Check.label(type) + " ban-vl " + value);
    }

    public void setBanMode(BanRules.Mode value, String actor) {
        file.change("punishment.mode", value.name().toLowerCase(java.util.Locale.ROOT), actor, "set auto-ban mode " + value);
        banRules = banRules.withMode(value);
        banRulesChanged.run();
    }

    /** Simple mode: whether every flag counts towards ban-vl, not only confirmed violations. */
    public void setCountFlags(boolean value, String actor) {
        file.change("punishment.simple.count-flags", value, actor, "set auto-ban count-flags " + value);
        banRules = banRules.withCountFlags(value);
        banRulesChanged.run();
    }

    /** Applies everything under {@code checks:}; {@code nextRules} holds the general auto-ban settings. */
    private void readChecks(FileConfiguration file, BanRules nextRules) {
        CheckConfig next = CheckConfig.defaults();
        for (CheckType type : CheckType.values()) {
            try {
                next = next.with(type, new CheckSettings((Boolean) CheckFileValues.value(file, type, "enabled"),
                        (Boolean) CheckFileValues.value(file, type, "alerts"),
                        (Double) CheckFileValues.value(file, type, "threshold"),
                        (Double) CheckFileValues.value(file, type, "decay"),
                        (Double) CheckFileValues.value(file, type, "margin")));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("Invalid settings for " + Check.label(type) + " (" + e.getMessage()
                        + "); using defaults.");
            }
        }
        Punishments nextPunishments = Punishments.defaults();
        for (CheckType type : CheckType.values()) {
            nextPunishments = nextPunishments
                    .withMitigate(type, (Boolean) CheckFileValues.value(file, type, "mitigate"))
                    .withSetbackVl(type, (Integer) CheckFileValues.value(file, type, "setback-vl"));
            nextRules = nextRules.withBanVl(type, (Integer) CheckFileValues.value(file, type, "ban-vl"))
                    .withWeight(type, (Double) CheckFileValues.value(file, type, "ban-weight"));
        }
        config = next;
        punishments = nextPunishments;
        banRules = nextRules;
    }

    /** Writes the five {@link CheckSettings} values of one check; defaults are left out of the file. */
    private static void writeSettings(FileConfiguration file, CheckType type, CheckSettings value) {
        write(file, type, "enabled", value.enabled);
        write(file, type, "alerts", value.alerts);
        write(file, type, "threshold", value.threshold);
        write(file, type, "decay", value.decay);
        write(file, type, "margin", value.margin);
    }

    /** Only what changes is written, so a check that is off as a whole does not end up with a switch per rule. */
    private static void write(FileConfiguration file, CheckType type, String key, Object value) {
        if (!CheckFileValues.same(CheckFileValues.value(file, type, key), value)) {
            CheckFileValues.set(file, type, key, value);
        }
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }
}
