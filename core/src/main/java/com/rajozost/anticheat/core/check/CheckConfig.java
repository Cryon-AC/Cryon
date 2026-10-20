package com.rajozost.anticheat.core.check;

import java.util.EnumMap;
import java.util.Map;

/** Immutable settings for every check. Replaced as a whole when the configuration changes. */
public final class CheckConfig {

    /**
     * Defaults, measured on the first real corpus (2026-10-20: 1,170 legit hits with zero failed attacks for every
     * check). See {@code docs/checks/}.
     */
    public static final CheckSettings DEFAULT_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    private final Map<CheckType, CheckSettings> settings;

    private CheckConfig(Map<CheckType, CheckSettings> settings) {
        this.settings = settings;
    }

    public static CheckConfig defaults() {
        Map<CheckType, CheckSettings> map = new EnumMap<>(CheckType.class);
        for (CheckType t : CheckType.values()) {
            map.put(t, DEFAULT_SETTINGS);
        }
        return new CheckConfig(map);
    }

    public CheckSettings get(CheckType type) {
        return settings.get(type);
    }

    public CheckConfig with(CheckType type, CheckSettings value) {
        Map<CheckType, CheckSettings> map = new EnumMap<>(settings);
        map.put(type, value);
        return new CheckConfig(map);
    }
}
