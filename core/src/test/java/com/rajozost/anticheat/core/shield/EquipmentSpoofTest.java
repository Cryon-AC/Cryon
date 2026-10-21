package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EquipmentSpoofTest {

    @Test
    void damageableItemsAreSentUndamaged() {
        assertEquals(0, EquipmentSpoof.damage(1561, 900)); // diamond sword
        assertEquals(0, EquipmentSpoof.damage(363, 12));   // diamond helmet
        assertEquals(0, EquipmentSpoof.damage(384, 0));    // bow
    }

    @Test
    void variantDamageValuesAreKept() {
        assertEquals(16421, EquipmentSpoof.damage(0, 16421)); // splash potion of healing
        assertEquals(1, EquipmentSpoof.damage(0, 1));         // notch apple
        assertEquals(14, EquipmentSpoof.damage(0, 14));       // red wool
        assertEquals(3, EquipmentSpoof.damage(0, 3));         // player skull
    }

    @Test
    void onlyVisualTagsAreKept() {
        assertTrue(EquipmentSpoof.keepRootTag("SkullOwner"));
        assertTrue(EquipmentSpoof.keepRootTag("BlockEntityTag"));
        for (String leak : new String[]{"ench", "StoredEnchantments", "display", "AttributeModifiers", "Unbreakable",
                "RepairCost", "HideFlags", "CustomPotionEffects", "author", "title", "pages"}) {
            assertFalse(EquipmentSpoof.keepRootTag(leak), leak);
        }
        assertTrue(EquipmentSpoof.keepDisplayTag("color"));
        assertFalse(EquipmentSpoof.keepDisplayTag("Name"));
        assertFalse(EquipmentSpoof.keepDisplayTag("Lore"));
    }

    @Test
    void glintOnlyForEnchantedItemsWhenKept() {
        assertTrue(EquipmentSpoof.glint(true, true));
        assertFalse(EquipmentSpoof.glint(true, false));
        assertFalse(EquipmentSpoof.glint(false, true));
    }

    @Test
    void armorTiersBecomeLeather() {
        assertEquals("minecraft:leather_helmet", EquipmentSpoof.leatherFor("minecraft:diamond_helmet"));
        assertEquals("minecraft:leather_chestplate", EquipmentSpoof.leatherFor("iron_chestplate"));
        assertEquals("minecraft:leather_leggings", EquipmentSpoof.leatherFor("minecraft:golden_leggings"));
        assertEquals("minecraft:leather_boots", EquipmentSpoof.leatherFor("minecraft:chainmail_boots"));
    }

    @Test
    void otherItemsAreNotDisguised() {
        assertNull(EquipmentSpoof.leatherFor("minecraft:leather_helmet"));
        assertNull(EquipmentSpoof.leatherFor("minecraft:diamond_sword"));
        assertNull(EquipmentSpoof.leatherFor("minecraft:pumpkin"));
        assertNull(EquipmentSpoof.leatherFor("minecraft:skull"));
        assertNull(EquipmentSpoof.leatherFor("minecraft:iron_horse_armor"));
    }
}
