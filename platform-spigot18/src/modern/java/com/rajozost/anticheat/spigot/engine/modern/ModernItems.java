package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.spigot.engine.NumericItemIds;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * A modern server's item types by {@link Material}: the numeric id the checks and the traces know ({@link
 * NumericItemIds}), and what using it does ({@code Item.use}). Like {@code ItemUseKinds} it reads the inventory on the
 * network thread without a lock: a stack moved in the same moment gives a wrong answer at worst.
 */
final class ModernItems {

    private static final byte NONE = 0;
    private static final byte BOW = 1;
    /** Eaten or drunk in 32 ticks: whatever the hunger, or only when hungry. */
    private static final byte ALWAYS = 2;
    private static final byte FOOD = 3;
    /**
     * Used for another time than {@code USE_CONSUME} means, or only in a state that the inventory does not show (a
     * loaded crossbow, a shield on cooldown, a riptide trident out of the water).
     */
    private static final byte UNCLEAR = 4;

    /** {@code FoodData.needsFood} is true below 20; at 19 the client may not yet know the server's level. */
    private static final int SURELY_HUNGRY = 18;
    private static final int FULL = 20;

    /** {@code ItemMeta.isGlider}, null on a server before 1.21.2. */
    private static final MethodHandle IS_GLIDER = isGlider();

    private static final short[] IDS;
    private static final byte[] USES;

    static {
        Material[] all = Material.values();
        IDS = new short[all.length];
        USES = new byte[all.length];
        for (Material m : all) {
            if (m.isLegacy()) {
                continue;
            }
            String name = m.getKey().getKey();
            IDS[m.ordinal()] = (short) NumericItemIds.of(name);
            USES[m.ordinal()] = use(m, name);
        }
    }

    private ModernItems() {
    }

    /** Builds the tables (about 2,000 types), so the first click does not. */
    static void load() {
    }

    private static byte use(Material type, String name) {
        switch (name) {
            case "bow":
                return BOW;
            case "potion":
            case "milk_bucket":
            case "golden_apple":
            case "enchanted_golden_apple":
            case "suspicious_stew":
            case "ominous_bottle":
                return ALWAYS;
            case "honey_bottle": // 40 ticks
            case "dried_kelp": // 16 ticks
            case "chorus_fruit": // a cooldown
            case "crossbow":
            case "trident":
            case "shield":
            case "spyglass":
            case "goat_horn":
            case "brush":
                return UNCLEAR;
            default:
                return name.endsWith("_spear") || name.endsWith("bundle") ? UNCLEAR : type.isEdible() ? FOOD : NONE;
        }
    }

    /** The numeric id in the hotbar slot (the server's selected one for -1) or the off hand; 0 for none, -1 if unknown. */
    static int id(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            ItemStack item = stack(((Player) bukkitPlayer).getInventory(), slot);
            return item == null ? 0 : IDS[item.getType().ordinal()];
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** The item's type, null for none or if it is not known. */
    static Material type(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return null;
        }
        try {
            ItemStack item = stack(((Player) bukkitPlayer).getInventory(), slot);
            return item == null ? null : item.getType();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * What using that item does. By its type alone: a plugin's item whose components change its use ({@code
     * consumable}, {@code blocks_attacks}) is judged by its type, until NoSlow comes to modern servers.
     */
    static int use(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return ConnectionEvents.USE_UNKNOWN;
        }
        Player player = (Player) bukkitPlayer;
        try {
            PlayerInventory inventory = player.getInventory();
            ItemStack item = stack(inventory, slot);
            if (item == null) {
                return ConnectionEvents.USE_NONE;
            }
            switch (USES[item.getType().ordinal()]) {
                case BOW:
                    return player.getGameMode() == GameMode.CREATIVE || hasArrow(inventory)
                            ? ConnectionEvents.USE_BOW : ConnectionEvents.USE_NONE;
                case ALWAYS:
                    return ConnectionEvents.USE_CONSUME;
                case FOOD:
                    int food = player.getFoodLevel();
                    // Creative eats whatever the hunger; servers may give a food its own cooldown or time.
                    return food <= SURELY_HUNGRY ? ConnectionEvents.USE_CONSUME
                            : food < FULL || player.getGameMode() == GameMode.CREATIVE ? ConnectionEvents.USE_UNCLEAR
                            : ConnectionEvents.USE_NONE;
                case UNCLEAR:
                    return ConnectionEvents.USE_UNCLEAR;
                default:
                    return ConnectionEvents.USE_NONE;
            }
        } catch (RuntimeException e) {
            return ConnectionEvents.USE_UNKNOWN;
        }
    }

    /**
     * {@code LivingEntity.canGlide}: an elytra, from 1.21.2 on any armor with the {@code glider} component. An elytra it
     * carries counts: it may have worn that when it started, and changed it since.
     */
    static boolean glides(PlayerInventory inventory) {
        for (ItemStack piece : inventory.getArmorContents()) {
            if (piece != null && glides(piece)) {
                return true;
            }
        }
        return inventory.contains(Material.ELYTRA) || inventory.getItemInOffHand().getType() == Material.ELYTRA;
    }

    private static boolean glides(ItemStack piece) {
        if (piece.getType() == Material.ELYTRA) {
            return true;
        }
        if (IS_GLIDER == null || !piece.hasItemMeta()) {
            return false;
        }
        try {
            return (boolean) IS_GLIDER.invoke(piece.getItemMeta());
        } catch (Throwable e) {
            return true; // not known
        }
    }

    /** A Riptide trident in reach of the hands; the client may have put it away since it threw itself. */
    static boolean riptide(PlayerInventory inventory) {
        for (int slot = 0; slot < 9; slot++) {
            if (riptide(inventory.getItem(slot))) {
                return true;
            }
        }
        return riptide(inventory.getItemInOffHand());
    }

    private static boolean riptide(ItemStack item) {
        return item != null && item.getType() == Material.TRIDENT && item.getEnchantmentLevel(Enchantment.RIPTIDE) > 0;
    }

    private static MethodHandle isGlider() {
        try {
            return MethodHandles.publicLookup().findVirtual(ItemMeta.class, "isGlider", MethodType.methodType(boolean.class));
        } catch (NoSuchMethodException | IllegalAccessException e) {
            return null; // before 1.21.2
        }
    }

    private static ItemStack stack(PlayerInventory inventory, int slot) {
        return inventory.getItem(slot >= 0 ? slot : inventory.getHeldItemSlot());
    }

    /** {@code Player.getProjectile}: the off hand counts too. */
    private static boolean hasArrow(PlayerInventory inventory) {
        Material offhand = inventory.getItemInOffHand().getType();
        return offhand == Material.ARROW || offhand == Material.TIPPED_ARROW || offhand == Material.SPECTRAL_ARROW
                || inventory.contains(Material.ARROW) || inventory.contains(Material.TIPPED_ARROW)
                || inventory.contains(Material.SPECTRAL_ARROW);
    }
}
