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

    /**
     * Timer checks judge every client tick (20 per second) instead of every attack, so decay is per tick and margin is
     * in milliseconds. See {@code docs/checks/timer.md}.
     */
    public static final CheckSettings TIMER_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 50.0D);
    public static final CheckSettings TIMER_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 300.0D);

    /**
     * Lag checks judge hold episodes, decay per client tick like the timer checks, and margin is extra milliseconds of
     * hold required. See {@code docs/checks/backtrack-fakelag.md}.
     */
    public static final CheckSettings LAG_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /**
     * InventoryWalkA judges walking ticks in an open window: margin is the walking ticks a window needs before it
     * fails, decay is per window closed without a failure. See {@code docs/checks/inventory.md}.
     */
    public static final CheckSettings INVENTORY_WALK_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 5.0D);

    private final Map<CheckType, CheckSettings> settings;

    private CheckConfig(Map<CheckType, CheckSettings> settings) {
        this.settings = settings;
    }

    public static CheckConfig defaults() {
        Map<CheckType, CheckSettings> map = new EnumMap<>(CheckType.class);
        for (CheckType t : CheckType.values()) {
            map.put(t, defaultSettings(t));
        }
        return new CheckConfig(map);
    }

    /** The built-in settings of a check, used when {@code config.yml} does not override them. */
    public static CheckSettings defaultSettings(CheckType type) {
        switch (type) {
            case TIMER_A:
                return TIMER_A_SETTINGS;
            case TIMER_B:
                return TIMER_B_SETTINGS;
            case BACKTRACK_A:
            case FAKELAG_A:
                return LAG_SETTINGS;
            case INVENTORY_WALK_A:
                return INVENTORY_WALK_A_SETTINGS;
            default:
                return DEFAULT_SETTINGS;
        }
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
