package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.component.ComponentType;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.PatchableComponentMap;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.rajozost.anticheat.core.shield.EquipmentSpoof;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link EspShield#strip} for the items of a modern server: how worn a piece is, its enchantments, name, lore,
 * attributes and contents go, what shows on it stays (trim, dye, potion, pattern, model). Items carry NBT up to 1.20.4
 * and components from 1.20.5 on.
 */
final class ModernGearStrip {

    /** What a client never shows of somebody else's item. Any other component may change how it looks. */
    private static final Set<ComponentType<?>> SECRET = new HashSet<>(Arrays.asList(ComponentTypes.DAMAGE,
            ComponentTypes.MAX_DAMAGE, ComponentTypes.UNBREAKABLE, ComponentTypes.UNBREAKABLE_MODERN,
            ComponentTypes.ENCHANTMENTS, ComponentTypes.STORED_ENCHANTMENTS, ComponentTypes.CUSTOM_NAME,
            ComponentTypes.LORE, ComponentTypes.ATTRIBUTE_MODIFIERS, ComponentTypes.REPAIR_COST,
            ComponentTypes.CUSTOM_DATA, ComponentTypes.CONTAINER, ComponentTypes.CONTAINER_LOOT,
            ComponentTypes.BUNDLE_CONTENTS, ComponentTypes.WRITABLE_BOOK_CONTENT,
            ComponentTypes.WRITTEN_BOOK_CONTENT, ComponentTypes.LODESTONE_TRACKER, ComponentTypes.LOCK));
    /** The tags that show, up to 1.20.4. */
    private static final Set<String> SHOWN = new HashSet<>(Arrays.asList("SkullOwner", "BlockEntityTag",
            "BlockStateTag", "CustomModelData", "Trim", "Potion", "CustomPotionColor", "Charged", "ChargedProjectiles",
            "map", "Explosion"));
    private static final String ENCHANTMENTS = "Enchantments";
    private static final String ITEMS = "Items";

    private final boolean components;

    ModernGearStrip(int serverProtocol) {
        this.components = serverProtocol >= Protocols.V1_20_5;
    }

    /** The stripped copy of an item, or the item itself when stripping changes nothing. */
    ItemStack strip(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return item;
        }
        return components ? withComponents(item) : withTag(item);
    }

    private static ItemStack withComponents(ItemStack item) {
        PatchableComponentMap all = item.getComponents();
        boolean secret = false;
        for (ComponentType<?> type : all.getPatches().keySet()) {
            secret |= SECRET.contains(type);
        }
        int amount = EquipmentSpoof.amount(item.getAmount());
        if (!secret) {
            return amount == item.getAmount() ? item : copy(item, amount).components(all).build();
        }
        PatchableComponentMap kept = all.copy();
        for (ComponentType<?> type : SECRET) {
            kept.getPatches().remove(type);
        }
        if (item.isEnchanted() && !kept.getPatches().containsKey(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)) {
            kept.getPatches().put(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, Optional.of(true));
        }
        return copy(item, amount).components(kept).build();
    }

    private static ItemStack withTag(ItemStack item) {
        NBTCompound tag = item.getNBT();
        int amount = EquipmentSpoof.amount(item.getAmount());
        if (tag == null || tag.isEmpty()) {
            return amount == item.getAmount() ? item : copy(item, amount).nbt(tag).build();
        }
        NBTCompound kept = new NBTCompound();
        for (Map.Entry<String, NBT> e : tag.getTags().entrySet()) {
            if (SHOWN.contains(e.getKey())) {
                kept.setTag(e.getKey(), e.getValue().copy());
            }
        }
        NBTCompound block = kept.getCompoundTagOrNull("BlockEntityTag");
        if (block != null) {
            block.removeTag(ITEMS);
        }
        NBT color = tag.getCompoundTagOrNull(EquipmentSpoof.DISPLAY) == null ? null
                : tag.getCompoundTagOrNull(EquipmentSpoof.DISPLAY).getTagOrNull("color");
        if (color != null) {
            NBTCompound display = new NBTCompound();
            display.setTag("color", color.copy());
            kept.setTag(EquipmentSpoof.DISPLAY, display);
        }
        NBT enchantments = tag.getTagOrNull(ENCHANTMENTS);
        if (enchantments instanceof NBTList && ((NBTList<?>) enchantments).size() > 0) {
            // The glint is drawn for any list that is not empty, whatever it holds.
            NBTList<NBTCompound> glint = NBTList.createCompoundList();
            glint.addTag(new NBTCompound());
            kept.setTag(ENCHANTMENTS, glint);
        }
        return amount == item.getAmount() && kept.equals(tag) ? item
                : copy(item, amount).nbt(kept.isEmpty() ? null : kept).build();
    }

    private static ItemStack.Builder copy(ItemStack item, int amount) {
        return ItemStack.builder().type(item.getType()).amount(amount).version(item.getVersion())
                .registryHolder(item.getRegistryHolder());
    }
}
