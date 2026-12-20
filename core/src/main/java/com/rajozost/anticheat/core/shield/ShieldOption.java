package com.rajozost.anticheat.core.shield;

/**
 * One switch of the anti-ESP shield (see {@code docs/checks/anti-esp.md}). Keys are the names under
 * {@code anti-esp:} in {@code config.yml} and never change meaning once released.
 */
public enum ShieldOption {

    /** Other players' health (metadata 6) is sent as a fixed value and their absorption (17) as 0. */
    HEALTH("health", true, "Fake health and absorption of other players"),
    /** Other players' potion effects are not sent, and their potion particle color (7, 8) is cleared. */
    EFFECTS("effects", true, "Hide other players' potion effects"),
    /** Other players' armor and held item lose durability, enchantments (the glint stays), names and lore. */
    EQUIPMENT("equipment", false, "Strip durability and enchantments of others' gear"),
    /**
     * Other players' entities all carry one shared name ({@code anti-esp.fake-name}); the real name is shown over
     * them by an armor stand and in the tab list (see {@link NameTags}). Applies to viewers who join afterwards.
     */
    NAMES("names", true, "One shared fake name for Nametags and Teams modules");

    private final String key;
    private final boolean defaultValue;
    private final String description;

    ShieldOption(String key, boolean defaultValue, String description) {
        this.key = key;
        this.defaultValue = defaultValue;
        this.description = description;
    }

    /** Key under {@code anti-esp:} in {@code config.yml}. */
    public String key() {
        return key;
    }

    public boolean defaultValue() {
        return defaultValue;
    }

    public String description() {
        return description;
    }
}
