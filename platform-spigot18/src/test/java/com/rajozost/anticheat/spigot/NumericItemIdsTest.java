package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.spigot.engine.NumericItemIds;
import org.junit.jupiter.api.Test;

class NumericItemIdsTest {

    @Test
    void namesHaveTheirNumericIds() {
        PacketEventsForTests.install();
        String[] names = {"air", "diamond_sword", "bow", "glowstone", "obsidian", "white_wool", "red_wool", "oak_door",
                "spruce_log", "oak_planks", "golden_apple", "enchanted_golden_apple", "player_head", "potion",
                "end_crystal", "totem_of_undying", "respawn_anchor", "wind_charge",
                "netherite_sword", "azalea", "no_such_item"};
        int[] ids = {0, 276, 261, 89, 49, 35, 35, 324, 17, 5, 322, 322, 397, 373, 426, 449,
                ConnectionEvents.ITEM_RESPAWN_ANCHOR, ConnectionEvents.ITEM_WIND_CHARGE, ConnectionEvents.ITEM_MODERN,
                ConnectionEvents.ITEM_MODERN, ConnectionEvents.ITEM_MODERN};
        for (int i = 0; i < names.length; i++) {
            assertEquals(ids[i], NumericItemIds.of(names[i]), names[i]);
        }
        int numeric = 0;
        for (ItemType type : ItemTypes.values()) {
            int id = NumericItemIds.of(type.getName().getKey());
            assertTrue(id >= 0 && id < 4096, type + ": " + id);
            numeric += id == ConnectionEvents.ITEM_MODERN ? 0 : 1;
        }
        assertTrue(numeric > 600, numeric + " items with a numeric id");
    }
}
