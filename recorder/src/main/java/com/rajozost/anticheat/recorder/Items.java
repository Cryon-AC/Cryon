package com.rajozost.anticheat.recorder;

import org.bukkit.Material;

/** Facts of the 1.8 items by their number; static data only, safe on the network threads. */
final class Items {

    private Items() {
    }

    /** {@code ConnectionEvents.serverSlotItem}'s key of a {@link Wire#stack}: without the damage of an item that wears. */
    @SuppressWarnings("deprecation") // 1.8 item ids
    static int key(int stack) {
        Material material = stack < 0 ? null : Material.getMaterial(stack >>> 16);
        return material != null && material.getMaxDurability() > 0 ? stack & ~0xFFFF : stack;
    }

    @SuppressWarnings("deprecation") // 1.8 item ids
    static boolean edible(int id) {
        Material material = Material.getMaterial(id);
        return material != null && material.isEdible();
    }
}
