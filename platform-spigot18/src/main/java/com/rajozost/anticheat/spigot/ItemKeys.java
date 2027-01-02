package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.combat.AttackCharge;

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

    /** {@code Material.getMaxDurability} of the 1.8 items: id, wear. */
    private static final int[] DURABLE = {
        256, 250, 257, 250, 258, 250, 259, 64, 261, 384, 267, 250, 268, 59, 269, 59, 270, 59, 271, 59, 272, 131, 273, 131,
        274, 131, 275, 131, 276, 1561, 277, 1561, 278, 1561, 279, 1561, 283, 32, 284, 32, 285, 32, 286, 32, 290, 59,
        291, 131, 292, 250, 293, 1561, 294, 32, 298, 55, 299, 80, 300, 75, 301, 65, 302, 165, 303, 240, 304, 225, 305, 195,
        306, 165, 307, 240, 308, 225, 309, 195, 310, 363, 311, 528, 312, 495, 313, 429, 314, 77, 315, 112, 316, 105,
        317, 91, 346, 64, 359, 238, 398, 25};
    private static final short[] WEAR = new short[512];

    static {
        for (int i = 0; i < DURABLE.length; i += 2) {
            WEAR[DURABLE[i]] = (short) DURABLE[i + 1];
        }
    }

    private ItemKeys() {
    }

    /** {@code id} is the 1.8 item id (-1 for an empty slot), {@code data} the stack's damage value. */
    static int key(int id, int data) {
        if (id < 0) {
            return ConnectionEvents.ITEM_EMPTY;
        }
        return (id & 0x7FFF) << 16 | (wear(id) > 0 ? 0 : data & 0xFFFF);
    }

    /** {@link ConnectionEvents#serverSlotKnockback}: it has Knockback, and only the server takes it from the hand. */
    static boolean hitsWithKnockback(WireStack stack) {
        if (stack.knockback <= 0 || !AttackCharge.keptOnUse(key(stack.id, stack.damage))) {
            return false;
        }
        int wear = wear(stack.id);
        return wear == 0 || wear - stack.damage >= WEAR_LEFT;
    }

    /** How much wear breaks the item, 0 for one that has none. */
    static int wear(int id) {
        return id >= 0 && id < WEAR.length ? WEAR[id] : 0;
    }
}
