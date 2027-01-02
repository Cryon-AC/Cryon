package com.rajozost.anticheat.spigot.engine;

import com.github.retrooper.packetevents.protocol.component.ComponentType;
import com.github.retrooper.packetevents.protocol.item.ItemStack;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * What an item may have of its own for a look-alike to have the same: its name, what it says and how it is drawn, and what
 * does the same on any item. Nothing that decides what a use does.
 */
public final class CopiedComponents {

    /** Mojang's names. */
    public static final Set<String> NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("custom_name",
            "item_name", "lore", "rarity", "enchantments", "enchantment_glint_override", "hide_additional_tooltip",
            "hide_tooltip", "tooltip_display", "tooltip_style", "item_model", "custom_model_data", "custom_data",
            "repair_cost", "unbreakable", "attribute_modifiers")));

    private CopiedComponents() {
    }

    /** It has nothing else of its own, nor was anything else of its type's taken from it. */
    public static boolean only(ItemStack item) {
        for (ComponentType<?> own : item.getComponents().getPatches().keySet()) {
            if (!NAMES.contains(own.getName().getKey())) {
                return false;
            }
        }
        return true;
    }

    /** {@code to} gets all that {@code from} has of its own. */
    public static void copy(ItemStack from, ItemStack to) {
        for (ComponentType<?> type : from.getComponents().getPatches().keySet()) {
            copy(from, to, type);
        }
    }

    private static <T> void copy(ItemStack from, ItemStack to, ComponentType<T> type) {
        to.setComponent(type, from.getComponent(type));
    }
}
