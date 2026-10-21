package com.rajozost.anticheat.core.shield;

/** Immutable on/off state of every {@link ShieldOption}; swapped as a whole, so network threads read it lock-free. */
public final class ShieldSettings {

    private final boolean[] values;

    private ShieldSettings(boolean[] values) {
        this.values = values;
    }

    public static ShieldSettings defaults() {
        boolean[] values = new boolean[ShieldOption.values().length];
        for (ShieldOption option : ShieldOption.values()) {
            values[option.ordinal()] = option.defaultValue();
        }
        return new ShieldSettings(values);
    }

    public boolean get(ShieldOption option) {
        return values[option.ordinal()];
    }

    public ShieldSettings with(ShieldOption option, boolean value) {
        boolean[] next = values.clone();
        next[option.ordinal()] = value;
        return new ShieldSettings(next);
    }

    public boolean health() {
        return get(ShieldOption.HEALTH);
    }

    public boolean effects() {
        return get(ShieldOption.EFFECTS);
    }

    public boolean equipment() {
        return get(ShieldOption.EQUIPMENT);
    }

    public boolean keepGlint() {
        return get(ShieldOption.KEEP_GLINT);
    }

    public boolean leatherArmor() {
        return get(ShieldOption.LEATHER_ARMOR);
    }

    public boolean names() {
        return get(ShieldOption.NAMES);
    }

    public boolean showRealNameInTab() {
        return get(ShieldOption.SHOW_REAL_NAME_IN_TAB);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        for (ShieldOption option : ShieldOption.values()) {
            b.append(b.length() == 0 ? "" : " ").append(option.key()).append('=').append(get(option));
        }
        return b.toString();
    }
}
