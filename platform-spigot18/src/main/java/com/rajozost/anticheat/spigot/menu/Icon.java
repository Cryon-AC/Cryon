package com.rajozost.anticheat.spigot.menu;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** The menu's items: each by its name since 1.13, and by 1.8's name and data value where that was another. */
enum Icon {
    ARMOR_STAND, ARROW, BARRIER, BEACON, BLAZE_ROD, BOOK, BOOKSHELF, CHEST, COMPASS, DIAMOND, DIAMOND_PICKAXE, DIAMOND_SWORD,
    ENDER_PEARL, FEATHER, IRON_AXE, IRON_INGOT, IRON_SWORD, LADDER, LAVA_BUCKET, LEATHER_BOOTS, NAME_TAG, NETHER_STAR,
    OBSIDIAN, PAINTING, PAPER, SLIME_BALL, TNT, TRIPWIRE_HOOK,
    BRICKS("BRICK", 0),
    CLOCK("WATCH", 0),
    COMPARATOR("REDSTONE_COMPARATOR", 0),
    ENDER_EYE("EYE_OF_ENDER", 0),
    GOLDEN_SWORD("GOLD_SWORD", 0),
    MAP("EMPTY_MAP", 0),
    REDSTONE_TORCH("REDSTONE_TORCH_ON", 0),
    SPLASH_POTION("POTION", 16421),
    WRITABLE_BOOK("BOOK_AND_QUILL", 0),
    GRAY_DYE("INK_SACK", 8),
    LIME_DYE("INK_SACK", 10),
    RED_DYE("INK_SACK", 1),
    LIME_TERRACOTTA("STAINED_CLAY", 5),
    RED_TERRACOTTA("STAINED_CLAY", 14),
    LIME_WOOL("WOOL", 5),
    RED_WOOL("WOOL", 14),
    WHITE_WOOL("WOOL", 0),
    YELLOW_WOOL("WOOL", 4),
    BLUE_STAINED_GLASS("STAINED_GLASS", 11),
    CYAN_STAINED_GLASS("STAINED_GLASS", 9),
    LIGHT_BLUE_STAINED_GLASS_PANE("STAINED_GLASS_PANE", 3),
    WHITE_STAINED_GLASS_PANE("STAINED_GLASS_PANE", 0);

    /** Whether this server has 1.8's names: some of them, such as BRICK, are another item since 1.13. */
    private static final boolean OLD = Material.getMaterial("INK_SACK") != null;

    private final String oldName;
    private final short oldData;

    Icon() {
        this(null, 0);
    }

    Icon(String oldName, int oldData) {
        this.oldName = oldName;
        this.oldData = (short) oldData;
    }

    ItemStack stack() {
        return OLD ? new ItemStack(Material.getMaterial(oldName == null ? name() : oldName), 1, oldData)
                : new ItemStack(Material.getMaterial(name()));
    }

    /** The green or red dye of a switch. */
    static Icon toggle(boolean on) {
        return on ? LIME_DYE : RED_DYE;
    }

    /** The green or red block of a check. */
    static Icon block(boolean on) {
        return on ? LIME_TERRACOTTA : RED_TERRACOTTA;
    }
}
