package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.attribute.AttributeOperation;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemAttributeModifiers;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemCustomModelData;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemTooltipStyle;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemUnbreakable;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemUseCooldown;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import java.util.Arrays;
import java.util.Collections;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** An item as a kit plugin gives it: everything a look-alike can have too, but for what it has of its own anyway. */
final class KitItem {

    static final int REPAIR_COST = 3;

    private KitItem() {
    }

    static void dress(ItemStack item) {
        item.setComponent(ComponentTypes.CUSTOM_NAME, Component.text("Kit ", NamedTextColor.GOLD)
                .append(Component.text("Item", NamedTextColor.RED, TextDecoration.BOLD)));
        item.setComponent(ComponentTypes.LORE, new ItemLore(Arrays.asList(Component.text("of a kit", NamedTextColor.GRAY),
                Component.empty())));
        item.setComponent(ComponentTypes.REPAIR_COST, REPAIR_COST);
        NBTCompound data = new NBTCompound();
        data.setTag("kit", new NBTString("crystal"));
        item.setComponent(ComponentTypes.CUSTOM_DATA, data);
        item.setComponent(ComponentTypes.CUSTOM_MODEL_DATA_LISTS, new ItemCustomModelData(7));
        item.setComponent(ComponentTypes.UNBREAKABLE_MODERN, new ItemUnbreakable(true));
        item.setComponent(ComponentTypes.TOOLTIP_STYLE, new ItemTooltipStyle(ResourceLocation.minecraft("kit")));
        item.setComponent(ComponentTypes.ATTRIBUTE_MODIFIERS, new ItemAttributeModifiers(Collections.singletonList(
                new ItemAttributeModifiers.ModifierEntry(Attributes.ARMOR, new ItemAttributeModifiers.Modifier(
                        ResourceLocation.minecraft("kit"), 2.0D, AttributeOperation.ADDITION),
                        ItemAttributeModifiers.EquipmentSlotGroup.OFFHAND))));
    }

    /** Something that decides what a use does: no look-alike takes its place. */
    static ItemStack special(ItemStack item) {
        item.setComponent(ComponentTypes.USE_COOLDOWN, new ItemUseCooldown(1.0F, ResourceLocation.minecraft("kit")));
        return item;
    }
}
