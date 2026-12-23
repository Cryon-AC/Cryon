package com.rajozost.anticheat.core.check;

/** Immutable settings for every check. Replaced as a whole when the configuration changes. */
public final class CheckConfig {

    private static final CheckType[] TYPES = CheckType.values();

    /** Index = {@link CheckType#ordinal()}. Never changed after construction. */
    private final CheckSettings[] settings;

    private CheckConfig(CheckSettings[] settings) {
        this.settings = settings;
    }

    public static CheckConfig defaults() {
        CheckSettings[] all = new CheckSettings[TYPES.length];
        for (CheckType t : TYPES) {
            all[t.ordinal()] = defaultSettings(t);
        }
        return new CheckConfig(all);
    }

    /** The built-in settings of a check, used when {@code config.yml} does not override them. */
    public static CheckSettings defaultSettings(CheckType type) {
        return type.rule().settings;
    }

    public CheckSettings get(CheckType type) {
        return settings[type.ordinal()];
    }

    public CheckConfig with(CheckType type, CheckSettings value) {
        CheckSettings[] copy = settings.clone();
        copy[type.ordinal()] = value;
        return new CheckConfig(copy);
    }

    /**
     * A config whose check {@code t} has {@code variants[stepByType[t.ordinal()]][t.ordinal()]}: one player's adaptive
     * strictness ({@code com.rajozost.anticheat.core.strictness}). One array, the settings themselves are shared.
     */
    public static CheckConfig composed(CheckSettings[][] variants, byte[] stepByType) {
        CheckSettings[] all = new CheckSettings[TYPES.length];
        for (int i = 0; i < all.length; i++) {
            all[i] = variants[stepByType[i]][i];
        }
        return new CheckConfig(all);
    }
}
