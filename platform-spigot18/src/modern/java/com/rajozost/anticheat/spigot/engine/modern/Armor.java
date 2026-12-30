package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.Worn;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * What the armor that the server has a player in does to its moves ({@link Worn}). One per drain lane: it allocates only
 * for enchantments it has not met, which the server keeps in an object of their own that never changes.
 */
final class Armor {

    private static final String ENCHANTMENTS = "net.minecraft.world.item.enchantment.ItemEnchantments";
    /** Before 1.20.5 they are a list in the item's tag, which the server also changes in place. */
    private static final boolean LISTS = ServerNames.known(ENCHANTMENTS) == null;
    private static final MethodHandle GET_ENCHANTMENTS = enchantments();
    private static final Object FEET = ServerNames.constant(ServerEntities.SLOT, "FEET");
    private static final Object LEGS = ServerNames.constant(ServerEntities.SLOT, "LEGS");
    private static final Object HEAD = ServerNames.constant(ServerEntities.SLOT, "HEAD");
    /** {@code PowderSnowBlock.canEntityWalkOnPowderSnow}. */
    private static final Object LEATHER_BOOTS = ServerNames.constant("net.minecraft.world.item.Items",
            "LEATHER_BOOTS");
    private static final Enchantment SOUL_SPEED = Enchantment.getByKey(NamespacedKey.minecraft("soul_speed"));
    private static final Enchantment DEPTH_STRIDER = Enchantment.getByKey(NamespacedKey.minecraft("depth_strider"));
    private static final Enchantment SWIFT_SNEAK = Enchantment.getByKey(NamespacedKey.minecraft("swift_sneak"));
    private static final Enchantment AQUA_AFFINITY = Enchantment.getByKey(NamespacedKey.minecraft("aqua_affinity"));

    /** Enchantments looked up last, by their object's hash. A power of two. */
    private static final int KEPT = 64;

    private final Slot boots = new Slot();
    private final Slot leggings = new Slot();
    private final Slot helmet = new Slot();

    /** What the enchantments looked up last do, for one place to wear them. */
    private static final class Slot {
        private final Object[] of = new Object[KEPT];
        private final int[] hashes = new int[KEPT];
        final int[] worn = new int[KEPT];

        static int at(Object enchantments) {
            return System.identityHashCode(enchantments) & KEPT - 1;
        }

        /** Whether {@link #worn} is to be read again there. */
        boolean isNew(int at, Object enchantments) {
            int hash = LISTS ? enchantments.hashCode() : 0;
            if (of[at] == enchantments && hashes[at] == hash) {
                return false;
            }
            of[at] = enchantments;
            hashes[at] = hash;
            return true;
        }
    }

    /** Looks the handles up, so the first drain does not. */
    static void load() {
    }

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
        int at = Slot.at(enchantments);
        if (boots.isNew(at, enchantments)) {
            ItemStack item = player.getInventory().getBoots();
            boots.worn[at] = Worn.of(false, level(item, SOUL_SPEED), level(item, DEPTH_STRIDER), 0);
        }
        return boots.worn[at];
    }

    private int leggings(Player player, Object stack) throws Throwable {
        Object enchantments = (Object) GET_ENCHANTMENTS.invokeExact(stack);
        int at = Slot.at(enchantments);
        if (leggings.isNew(at, enchantments)) {
            leggings.worn[at] = Worn.of(false, 0, 0, level(player.getInventory().getLeggings(), SWIFT_SNEAK));
        }
        return leggings.worn[at];
    }

    private int helmet(Player player, Object stack) throws Throwable {
        Object enchantments = (Object) GET_ENCHANTMENTS.invokeExact(stack);
        int at = Slot.at(enchantments);
        if (helmet.isNew(at, enchantments)) {
            helmet.worn[at] = level(player.getInventory().getHelmet(), AQUA_AFFINITY) > 0 ? Worn.AQUA_AFFINITY : 0;
        }
        return helmet.worn[at];
    }

    private static MethodHandle enchantments() {
        MethodType read = MethodType.methodType(Object.class, Object.class);
        if (!LISTS) {
            return ServerNames.find(ServerEntities.STACK, "getEnchantments", ENCHANTMENTS).asType(read);
        }
        MethodHandle list = ServerNames.find(ServerEntities.STACK, "getEnchantmentTags", "net.minecraft.nbt.ListTag");
        MethodHandle some = ServerNames.find(ServerEntities.STACK, "isEnchanted", "boolean");
        // Without any it would make a new empty list every time.
        MethodHandle none = MethodHandles.dropArguments(MethodHandles.constant(Object.class, "none"), 0, Object.class);
        return MethodHandles.guardWithTest(some.asType(MethodType.methodType(boolean.class, Object.class)),
                list.asType(read), none);
    }

    private static int level(ItemStack item, Enchantment enchantment) {
        return item == null ? 0 : item.getEnchantmentLevel(enchantment);
    }
}
