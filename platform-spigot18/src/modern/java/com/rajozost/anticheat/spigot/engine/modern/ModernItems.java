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
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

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
    private static final byte HELD = 4;
    /** Its client ends the use by itself, and tells nobody, when it no longer looks at a block ({@code onUseTick}). */
    private static final byte BRUSH = 5;

    /** {@code FoodData.needsFood} is true below 20; at 19 the client may not yet know the server's level. */
    private static final int SURELY_HUNGRY = 18;
    private static final int FULL = 20;

    /** The 1.8 data values that tell a check something: a potion of Instant Health, a player's head. */
    private static final int HEALING = 5;
    private static final int PLAYER = 3;
    private static final MethodHandle BASE_POTION = basePotion();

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
                return HELD;
            case "brush":
                return BRUSH;
            default:
                return name.endsWith("_spear") || name.endsWith("bundle") ? HELD : type.isEdible() ? FOOD : NONE;
        }
    }

    /** The numeric id in the hotbar slot (the server's selected one for -1) or the off hand; 0 for none, -1 if unknown. */
    static int id(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            ItemStack item = stack(((Player) bukkitPlayer).getInventory(), slot);
            return item == null ? 0 : id(item);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static int id(ItemStack item) {
        return IDS[item.getType().ordinal()];
    }

    /** {@code id << 16 | data} as {@link #id}, with the data value an item of its kind had in 1.8 if a check asks. */
    static int held(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            ItemStack item = stack(((Player) bukkitPlayer).getInventory(), slot);
            return item == null ? 0 : IDS[item.getType().ordinal()] << 16 | data(item);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static int data(ItemStack item) {
        Material type = item.getType();
        if (type == Material.PLAYER_HEAD) {
            return PLAYER;
        }
        return (type == Material.SPLASH_POTION || type == Material.POTION) && heals(item.getItemMeta()) ? HEALING : 0;
    }

    /** In place of the {@code getBasePotionData} of the API this compiles against, which newer servers drop. */
    private static MethodHandle basePotion() {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodType type = MethodType.methodType(PotionType.class);
        try {
            return lookup.findVirtual(PotionMeta.class, "getBasePotionType", type);
        } catch (ReflectiveOperationException e) {
            // Before 1.20.2.
        }
        try {
            Class<?> data = Class.forName("org.bukkit.potion.PotionData");
            return MethodHandles.filterReturnValue(lookup.findVirtual(PotionMeta.class, "getBasePotionData",
                    MethodType.methodType(data)), lookup.findVirtual(data, "getType", type));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("this server does not tell what a potion is", e);
        }
    }

    private static boolean heals(ItemMeta meta) {
        // HEALING or STRONG_HEALING, INSTANT_HEAL before 1.20.5.
        PotionType type = potion(meta);
        return type != null && (type.name().endsWith("HEALING") || type.name().equals("INSTANT_HEAL"));
    }

    /** What a potion of any kind is made of, null for a plugin's own effects. */
    static PotionType potion(ItemMeta meta) {
        if (!(meta instanceof PotionMeta)) {
            return null;
        }
        try {
            return (PotionType) BASE_POTION.invokeExact((PotionMeta) meta);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    static int plain(Object bukkitPlayer, int slot, int itemId) {
        if (!(bukkitPlayer instanceof Player)) {
            return 0;
        }
        try {
            ItemStack item = stack(((Player) bukkitPlayer).getInventory(), slot);
            return item != null && IDS[item.getType().ordinal()] == itemId && !item.hasItemMeta() ? item.getAmount() : 0;
        } catch (RuntimeException e) {
            return 0;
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

    /** {@link UseComponents#fullCharge} of that item. */
    static boolean fullCharge(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return false;
        }
        Player player = (Player) bukkitPlayer;
        try {
            return UseComponents.fullCharge(UseComponents.stack(player,
                    slot >= 0 ? slot : player.getInventory().getHeldItemSlot()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** What using that item does: by its type, unless its components make another use of it ({@link UseComponents}). */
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
            Object own = UseComponents.stack(player, slot >= 0 ? slot : inventory.getHeldItemSlot());
            int pace = UseComponents.ownPace(own);
            if (pace != UseComponents.NOT_OWN) {
                return pace;
            }
            byte use = USES[item.getType().ordinal()];
            switch (use != BRUSH && UseComponents.ownUse(own) ? HELD : use) {
                case BOW:
                    return player.getGameMode() == GameMode.CREATIVE || hasArrow(inventory)
                            ? ConnectionEvents.USE_BOW : ConnectionEvents.USE_NONE;
                case ALWAYS:
                    return ConnectionEvents.USE_CONSUME;
                case FOOD:
                    int food = player.getFoodLevel();
                    // Creative eats whatever the hunger; servers may give a food its own cooldown or time.
                    return food <= SURELY_HUNGRY ? ConnectionEvents.USE_CONSUME
                            : food < FULL || player.getGameMode() == GameMode.CREATIVE ? ConnectionEvents.USE_HELD
                            : ConnectionEvents.USE_NONE;
                case HELD:
                    return ConnectionEvents.USE_HELD;
                case BRUSH:
                    return ConnectionEvents.USE_UNCLEAR;
                default:
                    return ConnectionEvents.USE_NONE;
            }
        } catch (RuntimeException e) {
            return ConnectionEvents.USE_UNKNOWN;
        }
    }

    /** The highest Riptide of the tridents in reach of the hands; the client may have put one away since its throw. */
    static int riptide(PlayerInventory inventory) {
        int level = riptide(inventory.getItemInOffHand());
        for (int slot = 0; slot < 9; slot++) {
            level = Math.max(level, riptide(inventory.getItem(slot)));
        }
        return level;
    }

    private static int riptide(ItemStack item) {
        return item != null && item.getType() == Material.TRIDENT ? item.getEnchantmentLevel(Enchantment.RIPTIDE) : 0;
    }

    static ItemStack stack(PlayerInventory inventory, int slot) {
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
