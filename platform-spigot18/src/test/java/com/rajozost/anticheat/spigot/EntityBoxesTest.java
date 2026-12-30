package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EntityBoxesTest {

    @BeforeAll
    static void packetEvents() {
        PacketEventsForTests.install();
    }

    private static EntityBoxes boxes() {
        Map<String, double[]> sizes = new HashMap<>();
        sizes.put("minecraft:armadillo", new double[] {0.7D, 0.65D});
        sizes.put("minecraft:cow", new double[] {0.9D, 1.4D});
        sizes.put("minecraft:creaking", new double[] {0.9D, 2.7D});
        sizes.put("minecraft:warden", new double[] {0.9D, 2.9D});
        sizes.put("minecraft:iron_golem", new double[] {1.4D, 2.7D});
        return new EntityBoxes(Protocols.V1_21_11, sizes);
    }

    @Test
    void asLargeAsTheClientShowsIt() {
        EntityBoxes boxes = boxes();
        assertArrayEquals(new double[] {0.35D, 0.65D}, boxes.of(EntityTypes.ARMADILLO, Protocols.V1_20_5));
        assertArrayEquals(new double[] {0.45D, 1.4D}, boxes.of(EntityTypes.ARMADILLO, Protocols.V1_20_3), "a cow");
        assertArrayEquals(new double[] {0.45D, 2.7D}, boxes.of(EntityTypes.CREAKING, Protocols.V1_21_2));
        assertArrayEquals(new double[] {0.45D, 2.9D}, boxes.of(EntityTypes.CREAKING, Protocols.V1_21), "a warden");
        assertArrayEquals(new double[] {0.7D, 2.9D}, boxes.of(EntityTypes.CREAKING, Protocols.V1_17_1), "or a golem");
        assertNull(boxes.of(EntityTypes.ARMOR_STAND, Protocols.V1_21_11));
        assertEquals(0.45D, boxes.of(EntityTypes.COW, Protocols.V1_17_1)[0]);
    }

    @Test
    void whatOnlyPushes() {
        assertTrue(EntityBoxes.onlyPushes(EntityTypes.COW));
        assertTrue(EntityBoxes.onlyPushes(EntityTypes.SLIME));
        assertFalse(EntityBoxes.onlyPushes(EntityTypes.SHULKER));
        assertFalse(EntityBoxes.onlyPushes(EntityTypes.HAPPY_GHAST));
        assertFalse(EntityBoxes.onlyPushes(EntityTypes.RAVAGER));
        assertFalse(EntityBoxes.onlyPushes(EntityTypes.OAK_BOAT));
        assertFalse(EntityBoxes.onlyPushes(EntityTypes.MINECART));
    }
}
