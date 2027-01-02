package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemModel;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemRarity;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.rajozost.anticheat.spigot.engine.CopiedComponents;
import net.kyori.adventure.text.Component;

/**
 * Items that look, are named and work for a player as another one, which only a program can tell apart, and that other one.
 * Each in two looks, {@code 0} plain and {@code 1} as if it had been on an anvil, which nothing shows: an item only dips and
 * comes up again when it changes. {@code ClientOracleTest} compares them in Mojang's own clients.
 */
final class Lookalikes {

    private Lookalikes() {
    }

    /** The server's own item, or its look-alike, with all that the server's has of its own. */
    static ItemStack of(ItemStack real, boolean lookalike, int look) {
        ItemStack item = real.copy();
        if (lookalike) {
            item = of(real.getType()).amount(real.getAmount()).build();
            CopiedComponents.copy(real, item);
        }
        if (look > 0) {
            item.setComponent(ComponentTypes.REPAIR_COST, real.getComponentOr(ComponentTypes.REPAIR_COST, 0) ^ look);
        }
        return item;
    }

    private static ItemStack.Builder of(ItemType real) {
        return real == ItemTypes.TOTEM_OF_UNDYING ? totem() : real == ItemTypes.END_CRYSTAL ? crystal() : glowstone();
    }

    /** What a totem has of its own, but for what saves its holder: the server does that. Neither does anything when used. */
    private static ItemStack.Builder totem() {
        return as(ItemTypes.RECOVERY_COMPASS, ItemTypes.TOTEM_OF_UNDYING)
                .component(ComponentTypes.RARITY, ItemRarity.UNCOMMON)
                .component(ComponentTypes.MAX_STACK_SIZE, 1);
    }

    /** On obsidian and bedrock an armor stand swings, is used up and is refused as a crystal is; the server places the crystal. */
    private static ItemStack.Builder crystal() {
        return as(ItemTypes.ARMOR_STAND, ItemTypes.END_CRYSTAL)
                .component(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true)
                .component(ComponentTypes.MAX_STACK_SIZE, 64);
    }

    /** On any side of any block an item frame swings and is used up as glowstone is; the server charges the anchor. */
    private static ItemStack.Builder glowstone() {
        return as(ItemTypes.ITEM_FRAME, "block", ItemTypes.GLOWSTONE);
    }

    private static ItemStack.Builder as(ItemType item, ItemType shown) {
        return as(item, "item", shown);
    }

    /** {@code kind}: a block's item is named as the block. */
    private static ItemStack.Builder as(ItemType item, String kind, ItemType shown) {
        return ItemStack.builder().type(item)
                .component(ComponentTypes.ITEM_MODEL, new ItemModel(shown.getName()))
                .component(ComponentTypes.ITEM_NAME,
                        Component.translatable(kind + ".minecraft." + shown.getName().getKey()));
    }
}
