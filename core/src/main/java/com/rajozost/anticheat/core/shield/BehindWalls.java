package com.rajozost.anticheat.core.shield;

/** {@code anti-esp.behind-walls}: which other players a client is not sent while full blocks hide them from it. */
public enum BehindWalls {

    /** Every player in range is sent. */
    OFF("off", "Every player in range is sent"),
    /** Sneaking players: vanilla draws no name of theirs through a wall, so an honest player misses nothing. */
    SNEAKING("sneaking", "Sneaking players are not sent while blocks hide them"),
    /** Everyone; the names vanilla shows through walls go too. */
    ALL("all", "No player is sent while blocks hide it, its name included");

    public static final String KEY = "behind-walls";
    public static final BehindWalls DEFAULT = SNEAKING;

    private final String key;
    private final String description;

    BehindWalls(String key, String description) {
        this.key = key;
        this.description = description;
    }

    public String key() {
        return key;
    }

    public String description() {
        return description;
    }

    /** The next one, for a menu. */
    public BehindWalls next() {
        return values()[(ordinal() + 1) % values().length];
    }

    /** The value as an owner writes it (YAML reads a bare {@code off} as false), or null. */
    public static BehindWalls of(Object value) {
        if (Boolean.FALSE.equals(value)) {
            return OFF;
        }
        for (BehindWalls b : values()) {
            if (b.key.equalsIgnoreCase(String.valueOf(value))) {
                return b;
            }
        }
        return null;
    }
}
