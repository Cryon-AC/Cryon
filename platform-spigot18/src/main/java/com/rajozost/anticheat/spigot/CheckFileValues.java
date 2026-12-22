package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.punish.BanRules;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The per-check values in {@code config.yml} ({@code checks.<id>.<key>}). The file holds only what the owner changed:
 * a key it leaves out takes {@link #defaultValue}, so a default changed in a later build reaches every server that did
 * not set the key itself. Writers go through {@link #set}, which leaves a default value out of the file.
 */
final class CheckFileValues {

    /** Every per-check key, in the order {@link #set} callers and the old long config.yml wrote them. */
    static final String[] KEYS = {"enabled", "alerts", "threshold", "decay", "margin", "mitigate", "ban-vl",
            "ban-weight", "setback-vl"};

    /** Checks taken out of the plugin (the IDs are never reused): {@link #migrate} removes their old values. */
    static final String[] REMOVED_CHECKS = {"BacktrackD", "CombatScoreA", "AimJ", "AimO", "AimA", "AimB", "AimC",
            "AimE", "AimF", "AimG", "AimN", "AutoClickerF", "BlinkA", "BlinkC", "CriticalsC", "FakeLagB",
            "FastBowA", "FastEatA", "HitboxC", "KnockbackDelayB", "KnockbackDelayE", "KnockbackDisplaceA", "LagScoreA",
            "RegenA", "ShiftA", "SpeedB", "SpeedC", "StepA", "StepB", "VelocityD", "VelocityG"};

    /** Set once a config.yml listing every check with its defaults (before 2026-12-16) has been cut down. */
    static final String SHORT_CONFIG_MIGRATION = "migrations.short-config";

    private CheckFileValues() {
    }

    /** The value a check runs with when config.yml leaves {@code key} out. */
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
                return CheckService.defaultMitigate(type);
            case "ban-vl":
                return CheckService.defaultNoBan(type) ? 0 : BanRules.defaultBanVl(type);
            case "ban-weight":
                return CheckService.defaultNoBan(type) ? 0.0D : BanRules.defaultWeight(type);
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

    /** Writes one per-check value; a default value is removed instead, and so is a check left with no keys. */
    static void set(ConfigurationSection file, CheckType type, String key, Object value) {
        String section = "checks." + type.id();
        file.set(section + "." + key, same(value, defaultValue(type, key)) ? null : value);
        ConfigurationSection s = file.getConfigurationSection(section);
        if (s != null && s.getKeys(false).isEmpty()) {
            file.set(section, null);
        }
    }

    /** How many {@code retired} entries have been applied ({@link #migrate}); the list is append-only. */
    static final String RETIRED_MIGRATION = "migrations.retired-defaults";

    /**
     * Brings the per-check values of an existing config.yml up to date; true if anything changed. Once per entry
     * ({@link #RETIRED_MIGRATION} counts them): a value still at a retired default ({@code retired}: {check, key,
     * old default}) is removed, so the new default applies; an owner who sets the old value again afterwards keeps it.
     * Once ({@link #SHORT_CONFIG_MIGRATION}): every value equal to its current default is removed, so a config.yml
     * from before the short file keeps only the owner's own changes and follows later default changes.
     */
    static boolean migrate(ConfigurationSection file, Object[][] retired, Consumer<String> log) {
        boolean changed = false;
        for (String id : REMOVED_CHECKS) {
            if (file.isSet("checks." + id)) {
                file.set("checks." + id, null);
                log.accept("config.yml: checks." + id + " removed, that check no longer exists (STATUS.md)");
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
            String path = "checks." + type.id() + "." + r[1];
            if (file.isSet(path) && same(file.get(path), r[2])) {
                set(file, type, (String) r[1], null);
                log.accept("config.yml: " + path + " was the old default " + r[2] + ", now "
                        + defaultValue(type, (String) r[1]) + " (set it again to keep the old value)");
            }
        }
        if (applied < retired.length) {
            file.set(RETIRED_MIGRATION, retired.length);
            changed = true;
        }
        if (!file.getBoolean(SHORT_CONFIG_MIGRATION, false)) {
            int removed = 0;
            for (CheckType type : CheckType.values()) {
                ConfigurationSection s = file.getConfigurationSection("checks." + type.id());
                if (s == null) {
                    continue;
                }
                for (String key : KEYS) {
                    if (s.isSet(key) && same(s.get(key), defaultValue(type, key))) {
                        set(file, type, key, null);
                        removed++;
                    }
                }
            }
            file.set(SHORT_CONFIG_MIGRATION, true);
            changed = true;
            log.accept("config.yml: " + removed + " check values equal to the built-in defaults removed; the file"
                    + " now holds only your own changes, and later default changes reach the rest");
        }
        return changed;
    }
}
