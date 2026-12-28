package com.rajozost.anticheat.core.shield;

/** Immutable on/off state of every {@link ShieldOption}; swapped as a whole, so network threads read it lock-free. */
public final class ShieldSettings {

    /** The name every other player's entity is sent under when {@link ShieldOption#NAMES} is on. */
    public static final String DEFAULT_FAKE_NAME = "ANTICHEAT";

    /** Nothing is hidden. */
    public static final ShieldSettings OFF = new ShieldSettings(new boolean[ShieldOption.values().length],
            DEFAULT_FAKE_NAME);

    private final boolean[] values;
    private final String fakeName;

    private ShieldSettings(boolean[] values, String fakeName) {
        this.values = values;
        this.fakeName = fakeName;
    }

    public static ShieldSettings defaults() {
        boolean[] values = new boolean[ShieldOption.values().length];
        for (ShieldOption option : ShieldOption.values()) {
            values[option.ordinal()] = option.defaultValue();
        }
        return new ShieldSettings(values, DEFAULT_FAKE_NAME);
    }

    public boolean get(ShieldOption option) {
        return values[option.ordinal()];
    }

    public ShieldSettings with(ShieldOption option, boolean value) {
        boolean[] next = values.clone();
        next[option.ordinal()] = value;
        return new ShieldSettings(next, fakeName);
    }

    /** A valid player name (1-16 of A-Z, a-z, 0-9, _) or the default. */
    public ShieldSettings withFakeName(String name) {
        return new ShieldSettings(values, validName(name) ? name : DEFAULT_FAKE_NAME);
    }

    static boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    public String fakeName() {
        return fakeName;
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

    public boolean names() {
        return get(ShieldOption.NAMES);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        for (ShieldOption option : ShieldOption.values()) {
            b.append(b.length() == 0 ? "" : " ").append(option.key()).append('=').append(get(option));
        }
        return b.append(" fake-name=").append(fakeName).toString();
    }
}
