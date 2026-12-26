package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.combat.AttackCharge;
import org.bukkit.Material;

/**
 * The item key of a 1.8 stack for {@link ConnectionEvents#serverSlotItem}: {@code id << 16 | data}, with data 0 for an
 * item with durability (its data is the damage, which {@code ItemStack.isSameItem} ignores). Static item data only:
 * safe on the network thread.
 */
final class ItemKeys {

    /** The window 0 slots of the hotbar. */
    static final int HOTBAR_FIRST_SLOT = 36;
    static final int HOTBAR_LAST_SLOT = 44;
    /** A client counts the wear of its own hits: nearer to breaking, it may break an item the server still has. */
    private static final int WEAR_LEFT = 64;

    private ItemKeys() {
    }

    /** {@code id} is the 1.8 item id (-1 for an empty slot), {@code data} the stack's damage value. */
    @SuppressWarnings("deprecation") // 1.8 item ids
    static int key(int id, int data) {
        if (id < 0) {
            return ConnectionEvents.ITEM_EMPTY;
        }
        Material material = Material.getMaterial(id);
        boolean durable = material != null && material.getMaxDurability() > 0;
        return (id & 0x7FFF) << 16 | (durable ? 0 : data & 0xFFFF);
    }

    /** {@link ConnectionEvents#serverSlotKnockback}: it has Knockback, and only the server takes it from the hand. */
    @SuppressWarnings("deprecation") // 1.8 item ids
    static boolean hitsWithKnockback(WireStack stack) {
        if (stack.knockback <= 0 || !AttackCharge.keptOnUse(key(stack.id, stack.damage))) {
            return false;
        }
        Material material = Material.getMaterial(stack.id);
        int wear = material == null ? 0 : material.getMaxDurability();
        return wear == 0 || wear - stack.damage >= WEAR_LEFT;
    }
}
