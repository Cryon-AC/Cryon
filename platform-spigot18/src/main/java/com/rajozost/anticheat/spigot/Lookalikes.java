package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemModel;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemRarity;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.rajozost.anticheat.core.version.Protocols;
import net.kyori.adventure.text.Component;

/**
 * Items that look, are named and work for a player as another one, which only a program can tell apart, and that other one.
 * Each in two looks, {@code 0} plain and {@code 1} as if it had been on an anvil, which nothing shows: an item only dips and
 * comes up again when it changes. {@code ClientOracleTest} compares them in Mojang's own clients.
 */
final class Lookalikes {

    private Lookalikes() {
    }

    /** Items carry their picture's name from 1.21.2 on; the newest server whose clients were asked what they see is 26.4. */
    static boolean fit(int client, int server) {
        return Math.min(client, server) >= Protocols.V1_21_2 && server <= Protocols.V26_4;
    }

    static ItemStack totem(boolean lookalike, int look) {
        return (lookalike ? Totems.LOOKALIKES : Totems.REAL)[look];
    }

    static ItemStack crystals(boolean lookalike, int look, int amount) {
        return named(lookalike ? crystal() : ItemStack.builder().type(ItemTypes.END_CRYSTAL), look, amount);
    }

    /** Made at the first use, when the server's version is known. */
    private static final class Totems {
        static final ItemStack[] REAL = {real(0), real(1)};
        static final ItemStack[] LOOKALIKES = {lookalike(0), lookalike(1)};

        private static ItemStack real(int look) {
            return named(ItemStack.builder().type(ItemTypes.TOTEM_OF_UNDYING), look, 1);
        }

        /** What a totem has of its own, but for what saves its holder: the server does that. Neither does anything when used. */
        private static ItemStack lookalike(int look) {
            return named(as(ItemTypes.RECOVERY_COMPASS, ItemTypes.TOTEM_OF_UNDYING)
                    .component(ComponentTypes.RARITY, ItemRarity.UNCOMMON)
                    .component(ComponentTypes.MAX_STACK_SIZE, 1), look, 1);
        }
    }

    /** On obsidian and bedrock an armor stand swings, is used up and is refused as a crystal is; the server places the crystal. */
    private static ItemStack.Builder crystal() {
        return as(ItemTypes.ARMOR_STAND, ItemTypes.END_CRYSTAL)
                .component(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true)
                .component(ComponentTypes.MAX_STACK_SIZE, 64);
    }

    private static ItemStack.Builder as(ItemType item, ItemType shown) {
        return ItemStack.builder().type(item)
                .component(ComponentTypes.ITEM_MODEL, new ItemModel(shown.getName()))
                .component(ComponentTypes.ITEM_NAME, Component.translatable("item.minecraft." + shown.getName().getKey()));
    }

    private static ItemStack named(ItemStack.Builder item, int look, int amount) {
        return (look == 0 ? item : item.component(ComponentTypes.REPAIR_COST, look)).amount(amount).build();
    }
}
