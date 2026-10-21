package com.rajozost.anticheat.core.shield;

/**
 * How another player's armor and held item are stripped (1.8 item NBT). The item type always stays, so armor models,
 * bow, block and eat animations still work. Everything an ESP or ArmorHUD reads (durability, enchantments, custom
 * names, lore, attributes, book authors) goes; only tags that change how the item looks are kept.
 */
public final class EquipmentSpoof {

    /** The 1.8 enchantment list tag. */
    public static final String ENCHANTMENTS = "ench";
    /** Enchanted books keep theirs here; they glint too. */
    public static final String STORED_ENCHANTMENTS = "StoredEnchantments";
    public static final String DISPLAY = "display";
    /** Dummy enchantment that keeps the glint: id 0 (protection) level 1. */
    public static final short GLINT_ID = 0;
    public static final short GLINT_LEVEL = 1;

    private EquipmentSpoof() {
    }

    /**
     * The damage value to send. Items with durability (tools, weapons, armor: {@code maxDamage > 0}) are sent
     * undamaged. For every other item the damage value is its variant (wool color, potion type, golden apple, skull
     * type) and is kept, because the client needs it to render the item.
     */
    public static int damage(int maxDamage, int damage) {
        return maxDamage > 0 ? 0 : damage;
    }

    /**
     * Root tags kept: {@code SkullOwner} (the skin of a worn head) and {@code BlockEntityTag} (banner patterns).
     * {@code display} is handled by {@link #keepDisplayTag}, enchantments by {@link #glint}.
     */
    public static boolean keepRootTag(String name) {
        return "SkullOwner".equals(name) || "BlockEntityTag".equals(name);
    }

    /** Inside {@code display}, only {@code color} (dyed leather armor, so team colors still show) is kept. */
    public static boolean keepDisplayTag(String name) {
        return "color".equals(name);
    }

    /** True if the stripped item gets the dummy enchantment: it was enchanted and the glint is kept. */
    public static boolean glint(boolean enchanted, boolean keepGlint) {
        return enchanted && keepGlint;
    }
}
