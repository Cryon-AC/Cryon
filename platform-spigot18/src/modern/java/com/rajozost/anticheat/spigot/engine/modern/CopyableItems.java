package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.spigot.engine.CopiedComponents;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 1.21.2+: the items a look-alike can have everything of, {@link CopiedComponents} (kits name theirs). Read without a lock, as
 * {@link ModernItems} does.
 */
final class CopyableItems {

    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String PATCH = "net.minecraft.core.component.DataComponentPatch";

    /** The server's {@code DataComponentType} of each. */
    private static final Predicate<Object> COPIED = copied()::contains;
    private static final MethodHandle OWN = ServerNames.find(STACK, "getComponentsPatch", PATCH)
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle WITHOUT = ServerNames.find(PATCH, "forget", PATCH, Predicate.class)
            .asType(MethodType.methodType(Object.class, Object.class, Predicate.class));
    private static final MethodHandle IS_EMPTY = ServerNames.find(PATCH, "isEmpty", "boolean")
            .asType(MethodType.methodType(boolean.class, Object.class));

    private CopyableItems() {
    }

    /** Looks everything up, so a release without it says so at the start. */
    static void load() {
    }

    private static Set<Object> copied() {
        Set<Object> types = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String name : CopiedComponents.NAMES) {
            String field = name.toUpperCase(Locale.ROOT);
            if (ServerNames.hasField("net.minecraft.core.component.DataComponents", field)) { // not every release has all
                types.add(ServerNames.constant("net.minecraft.core.component.DataComponents", field));
            }
        }
        return types;
    }

    static int amount(Object player, int slot, int itemId) {
        ItemStack item = item(player, slot, itemId);
        return item == null ? 0 : item.getAmount();
    }

    /** As the server writes it into a packet and PacketEvents reads it; null too if that loses anything. */
    static com.github.retrooper.packetevents.protocol.item.ItemStack stack(Object player, int slot, int itemId) {
        ItemStack item = item(player, slot, itemId);
        if (item == null) {
            return null;
        }
        try {
            com.github.retrooper.packetevents.protocol.item.ItemStack read = SpigotConversionUtil.fromBukkitItemStack(item);
            return !read.hasComponentPatches() || CopiedComponents.only(read)
                    && item.equals(SpigotConversionUtil.toBukkitItemStack(read)) ? read : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ItemStack item(Object player, int slot, int itemId) {
        if (!(player instanceof Player)) {
            return null;
        }
        try {
            ItemStack item = ModernItems.stack(((Player) player).getInventory(), slot);
            return item != null && ModernItems.id(item) == itemId
                    && (!item.hasItemMeta() || only(UseComponents.stack((Player) player, slot))) ? item : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean only(Object stack) {
        try {
            return (boolean) IS_EMPTY.invokeExact((Object) WITHOUT.invokeExact((Object) OWN.invokeExact(stack), COPIED));
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }
}
