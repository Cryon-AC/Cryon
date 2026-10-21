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
    /** Other players' armor and held item lose durability, enchantments, names and lore. */
    EQUIPMENT("equipment", true, "Strip durability and enchantments of others' gear"),
    /** With {@link #EQUIPMENT}: enchanted items keep their glint through one dummy enchantment. */
    KEEP_GLINT("keep-glint", true, "Keep the enchantment glint on stripped gear"),

    /** With {@link #EQUIPMENT}: chainmail, iron, gold and diamond armor is sent as leather, so the tier is hidden. */
    LEATHER_ARMOR("leather-armor", false, "Show all of others' armor as leather"),
    /** Other players get a per-viewer pseudonym instead of their name (applies to viewers who join afterwards). */
    NAMES("names", false, "Replace other players' names with pseudonyms"),
    /** With {@link #NAMES}: the tab list shows the real name. Makes the spoof bypassable through the UUID. */
    SHOW_REAL_NAME_IN_TAB("show-real-name-in-tab", false, "Show real names in the tab list");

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
