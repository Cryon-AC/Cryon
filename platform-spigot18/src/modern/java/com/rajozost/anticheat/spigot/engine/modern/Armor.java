package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.Worn;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;

/**
 * What the armor that the server has a player in does to its moves ({@link Worn}). One per drain lane: it allocates only
 * for enchantments it has not met, which the server keeps in an object of their own that never changes.
 */
final class Armor {

    private static final MethodHandle GET_ENCHANTMENTS = ServerBlocks.find(ServerEntities.STACK, "getEnchantments",
            "net.minecraft.world.item.enchantment.ItemEnchantments")
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final Object FEET = ServerBlockReader.constant(ServerEntities.SLOT, "FEET");
    private static final Object LEGS = ServerBlockReader.constant(ServerEntities.SLOT, "LEGS");
    private static final Object HEAD = ServerBlockReader.constant(ServerEntities.SLOT, "HEAD");
    /** {@code PowderSnowBlock.canEntityWalkOnPowderSnow}. */
    private static final Object LEATHER_BOOTS = ServerBlockReader.constant("net.minecraft.world.item.Items",
            "LEATHER_BOOTS");
    private static final Enchantment SOUL_SPEED = Enchantment.getByKey(NamespacedKey.minecraft("soul_speed"));
    private static final Enchantment DEPTH_STRIDER = Enchantment.getByKey(NamespacedKey.minecraft("depth_strider"));
    private static final Enchantment SWIFT_SNEAK = Enchantment.getByKey(NamespacedKey.minecraft("swift_sneak"));
    private static final Enchantment AQUA_AFFINITY = Enchantment.getByKey(NamespacedKey.minecraft("aqua_affinity"));

    /** Enchantments looked up last, by their object's hash. A power of two. */
    private static final int KEPT = 64;

    private final Object[] boots = new Object[KEPT];
    private final int[] onBoots = new int[KEPT];
    private final Object[] leggings = new Object[KEPT];
    private final int[] onLeggings = new int[KEPT];
    private final Object[] helmets = new Object[KEPT];
    private final int[] onHelmet = new int[KEPT];

    /** {@code enchanted}: the client asks for the enchantments too (up to 1.20.6). Main thread, or a drain lane. */
    int worn(Player player, boolean enchanted) {
        try {
            Object p = ServerBlocks.player(player);
            Object feet = (Object) ServerEntities.GET_WORN.invokeExact(p, FEET);
            int worn = Worn.of((Object) ServerEntities.GET_ITEM.invokeExact(feet) == LEATHER_BOOTS, 0, 0, 0);
            return enchanted ? worn | boots(player, feet)
                    | leggings(player, (Object) ServerEntities.GET_WORN.invokeExact(p, LEGS))
                    | helmet(player, (Object) ServerEntities.GET_WORN.invokeExact(p, HEAD)) : worn;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    private int boots(Player player, Object stack) throws Throwable {
        Object enchantments = (Object) GET_ENCHANTMENTS.invokeExact(stack);
        int at = System.identityHashCode(enchantments) & KEPT - 1;
        if (boots[at] != enchantments) {
            ItemStack item = player.getInventory().getBoots();
            onBoots[at] = Worn.of(false, level(item, SOUL_SPEED), level(item, DEPTH_STRIDER), 0);
            boots[at] = enchantments;
        }
        return onBoots[at];
    }

    private int leggings(Player player, Object stack) throws Throwable {
        Object enchantments = (Object) GET_ENCHANTMENTS.invokeExact(stack);
        int at = System.identityHashCode(enchantments) & KEPT - 1;
        if (leggings[at] != enchantments) {
            onLeggings[at] = Worn.of(false, 0, 0, level(player.getInventory().getLeggings(), SWIFT_SNEAK));
            leggings[at] = enchantments;
        }
        return onLeggings[at];
    }

    private int helmet(Player player, Object stack) throws Throwable {
        Object enchantments = (Object) GET_ENCHANTMENTS.invokeExact(stack);
        int at = System.identityHashCode(enchantments) & KEPT - 1;
        if (helmets[at] != enchantments) {
            onHelmet[at] = level(player.getInventory().getHelmet(), AQUA_AFFINITY) > 0 ? Worn.AQUA_AFFINITY : 0;
            helmets[at] = enchantments;
        }
        return onHelmet[at];
    }

    private static int level(ItemStack item, Enchantment enchantment) {
        return item == null ? 0 : item.getEnchantmentLevel(enchantment);
    }
}
