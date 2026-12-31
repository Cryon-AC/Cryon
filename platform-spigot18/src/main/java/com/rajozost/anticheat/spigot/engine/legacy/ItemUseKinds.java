package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * What a 1.8 item use ({@code C08} with face 255) does with the held item, from the server's view when the packet
 * arrives (SureUse). Mirrors {@code Item.onItemRightClick} of the 1.8 items that call {@code setItemInUse}: swords
 * always, bows with an arrow in the inventory or in creative, food when the player can eat (golden apples always),
 * drinkable potions and milk. Called on the network thread, which reads the inventory without a lock: a stack moved
 * in the same moment gives a wrong answer at worst, never an exception.
 */
final class ItemUseKinds {

    /** {@code ItemPotion.isSplash}: bit 14 of the damage value. */
    private static final int SPLASH_BIT = 0x4000;
    /** {@code FoodStats.needFood} is true below 20; at 19 the client may not yet know the server's level. */
    private static final int SURELY_HUNGRY = 18;
    private static final int FULL = 20;

    private ItemUseKinds() {
    }

    /**
     * The held item as {@code id << 16 | damage} (0 for an empty hand), -1 if not known; {@code heldSlot} as for
     * {@link #of}.
     */
    @SuppressWarnings("deprecation") // 1.8 item ids
    static int held(Object bukkitPlayer, int heldSlot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            PlayerInventory inventory = ((Player) bukkitPlayer).getInventory();
            ItemStack item = inventory.getItem(heldSlot >= 0 ? heldSlot : inventory.getHeldItemSlot());
            return item == null ? 0 : (item.getTypeId() & 0x7FFF) << 16 | (item.getDurability() & 0xFFFF);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** The held item's id from the server's inventory, 0 for an empty hand, -1 if not known. */
    @SuppressWarnings("deprecation") // 1.8 item ids
    static int heldId(Object bukkitPlayer, int heldSlot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            Player player = (Player) bukkitPlayer;
            ItemStack item = player.getInventory().getItem(heldSlot >= 0 ? heldSlot : player.getInventory().getHeldItemSlot());
            return item == null ? 0 : item.getTypeId();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** {@code heldSlot}: the hotbar slot from the client's last C09 or the server's last S09, or -1. */
    static int of(Object bukkitPlayer, int heldSlot) {
        if (!(bukkitPlayer instanceof Player)) {
            return ConnectionEvents.USE_UNKNOWN;
        }
        Player player = (Player) bukkitPlayer;
        try {
            PlayerInventory inventory = player.getInventory();
            ItemStack item = inventory.getItem(heldSlot >= 0 ? heldSlot : inventory.getHeldItemSlot());
            if (item == null) {
                return ConnectionEvents.USE_NONE;
            }
            Material type = item.getType();
            switch (type) {
                case WOOD_SWORD:
                case STONE_SWORD:
                case IRON_SWORD:
                case GOLD_SWORD:
                case DIAMOND_SWORD:
                    return ConnectionEvents.USE_BLOCK;
                case BOW:
                    return player.getGameMode() == GameMode.CREATIVE || inventory.contains(Material.ARROW)
                            ? ConnectionEvents.USE_BOW : ConnectionEvents.USE_NONE;
                case POTION:
                    return (item.getDurability() & SPLASH_BIT) != 0
                            ? ConnectionEvents.USE_NONE : ConnectionEvents.USE_CONSUME;
                case MILK_BUCKET:
                case GOLDEN_APPLE:
                    return ConnectionEvents.USE_CONSUME;
                default:
                    break;
            }
            if (!type.isEdible()) {
                return ConnectionEvents.USE_NONE;
            }
            int food = player.getFoodLevel();
            return food <= SURELY_HUNGRY ? ConnectionEvents.USE_CONSUME
                    : food < FULL ? ConnectionEvents.USE_UNCLEAR : ConnectionEvents.USE_NONE;
        } catch (RuntimeException e) {
            return ConnectionEvents.USE_UNKNOWN;
        }
    }

    /** A shot with the bow in {@code heldSlot} ({@link #of}) takes the player's last arrow ({@code ItemBow}). */
    static boolean lastArrow(Object bukkitPlayer, int heldSlot) {
        if (!(bukkitPlayer instanceof Player)) {
            return false;
        }
        Player player = (Player) bukkitPlayer;
        try {
            PlayerInventory inventory = player.getInventory();
            ItemStack bow = inventory.getItem(heldSlot >= 0 ? heldSlot : inventory.getHeldItemSlot());
            if (bow == null || bow.getEnchantmentLevel(Enchantment.ARROW_INFINITE) > 0
                    || player.getGameMode() == GameMode.CREATIVE) {
                return false;
            }
            int arrows = 0;
            for (ItemStack stack : inventory.getContents()) {
                arrows += stack != null && stack.getType() == Material.ARROW ? stack.getAmount() : 0;
            }
            return arrows <= 1;
        } catch (RuntimeException e) {
            return true;
        }
    }
}
