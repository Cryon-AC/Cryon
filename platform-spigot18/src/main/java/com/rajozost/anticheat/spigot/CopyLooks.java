package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.LeatherArmorMeta;

/** What a copy of a player wears and which skin it has, so it looks like the player on the client that is shown it. */
final class CopyLooks {

    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.BOOTS, EquipmentSlot.LEGGINGS, EquipmentSlot.CHEST_PLATE,
            EquipmentSlot.HELMET};
    private static final Material[] IRON = {Material.IRON_BOOTS, Material.IRON_LEGGINGS, Material.IRON_CHESTPLATE,
            Material.IRON_HELMET};

    private CopyLooks() {
    }

    /** Main thread. What {@code player} holds and wears; {@code strip}: as Anti-ESP shows it to others. */
    static List<Equipment> gear(Player player, boolean strip) {
        org.bukkit.inventory.ItemStack[] armor = player.getInventory().getArmorContents();
        List<Equipment> gear = new ArrayList<>(5);
        gear.add(new Equipment(EquipmentSlot.MAIN_HAND, item(player.getItemInHand(), strip)));
        for (int i = 0; i < ARMOR.length && i < armor.length; i++) {
            gear.add(new Equipment(ARMOR[i], item(armor[i], strip)));
        }
        return gear;
    }

    /** An iron sword and full iron armor. */
    static List<Equipment> iron() {
        List<Equipment> gear = new ArrayList<>(5);
        gear.add(new Equipment(EquipmentSlot.MAIN_HAND, item(new org.bukkit.inventory.ItemStack(Material.IRON_SWORD),
                false)));
        for (int i = 0; i < ARMOR.length; i++) {
            gear.add(new Equipment(ARMOR[i], item(new org.bukkit.inventory.ItemStack(IRON[i]), false)));
        }
        return gear;
    }

    /** An iron sword and a leather tunic in {@code color}. */
    static List<Equipment> dyed(Color color) {
        org.bukkit.inventory.ItemStack tunic = new org.bukkit.inventory.ItemStack(Material.LEATHER_CHESTPLATE);
        LeatherArmorMeta meta = (LeatherArmorMeta) tunic.getItemMeta();
        meta.setColor(color);
        tunic.setItemMeta(meta);
        List<Equipment> gear = new ArrayList<>(2);
        gear.add(new Equipment(EquipmentSlot.MAIN_HAND, item(new org.bukkit.inventory.ItemStack(Material.IRON_SWORD),
                false)));
        gear.add(new Equipment(EquipmentSlot.CHEST_PLATE, item(tunic, false)));
        return gear;
    }

    private static ItemStack item(org.bukkit.inventory.ItemStack stack, boolean strip) {
        if (stack == null || stack.getType() == Material.AIR) {
            return ItemStack.EMPTY;
        }
        // Not by reflection: looking a method up on this class fails on 1.8.8, where a type of another method is missing.
        ItemStack item = SpigotConversionUtil.fromBukkitItemStack(stack);
        return strip && !item.isEmpty() ? EspShield.strip(item) : item;
    }

    /** The signed skin of the player's game profile; empty (Steve or Alex) if there is none. */
    static List<TextureProperty> skin(Player player) {
        List<TextureProperty> skin = new ArrayList<>(1);
        try {
            // Authlib is not on the compile path.
            Object profile = player.getClass().getMethod("getProfile").invoke(player);
            Object properties = profile.getClass().getMethod("getProperties").invoke(profile);
            Object textures = properties.getClass().getMethod("get", Object.class).invoke(properties, "textures");
            for (Object p : (Collection<?>) textures) {
                Class<?> k = p.getClass();
                skin.add(new TextureProperty((String) k.getMethod("getName").invoke(p),
                        (String) k.getMethod("getValue").invoke(p), (String) k.getMethod("getSignature").invoke(p)));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // A modern server's authlib names them otherwise; PacketEvents read them as the player joined.
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            return user == null ? new ArrayList<>() : new ArrayList<>(user.getProfile().getTextureProperties());
        }
        return skin;
    }
}
