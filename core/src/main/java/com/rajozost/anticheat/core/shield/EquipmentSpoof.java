package com.rajozost.anticheat.core.shield;

/**
 * How another player's armor and held item are stripped (1.8 item NBT). The item type always stays, so armor models,
 * bow, block and eat animations still work. Everything an ESP or ArmorHUD reads (durability, enchantments, custom
 * names, lore, attributes, book authors) goes; only tags that change how the item looks are kept.
 */
public final class EquipmentSpoof {

    public static final String DISPLAY = "display";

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
     * {@code display} is handled by {@link #keepDisplayTag}; enchantments always go, glint included.
     */
    public static boolean keepRootTag(String name) {
        return "SkullOwner".equals(name) || "BlockEntityTag".equals(name);
    }

    /** Inside {@code display}, only {@code color} (dyed leather armor, so team colors still show) is kept. */
    public static boolean keepDisplayTag(String name) {
        return "color".equals(name);
    }
}
