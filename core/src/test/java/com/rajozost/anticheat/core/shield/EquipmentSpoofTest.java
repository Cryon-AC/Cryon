package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
