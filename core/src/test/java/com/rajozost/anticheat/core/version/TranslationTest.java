package com.rajozost.anticheat.core.version;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

/** Between which two releases a player's movement is followed on a modern server, and what a client is told of. */
class TranslationTest {

    @Test
    void theClientsWhoseMovementIsFollowed() {
        assertTrue(Translation.follows(Protocols.V1_20_5, Protocols.V1_20_5));
        assertTrue(Translation.follows(Protocols.V1_20_5, Protocols.V1_21));
        assertTrue(Translation.follows(Protocols.V1_20_5, Protocols.V26_4));
        assertTrue(Translation.follows(Protocols.V26_4, Protocols.V1_21));
        assertTrue(Translation.follows(Protocols.V1_21, Protocols.V1_20_5));
        assertTrue(Translation.follows(Protocols.V26_4, Protocols.V1_20_5));
        assertFalse(Translation.follows(Protocols.V26_4 + 1, Protocols.V1_20_5));
        assertTrue(Translation.follows(Protocols.V1_20, Protocols.V1_20_5));
        assertTrue(Translation.follows(Protocols.V1_20, Protocols.V1_20));
        assertTrue(Translation.follows(Protocols.V26_4, Protocols.V1_20));
        assertFalse(Translation.follows(Protocols.V26_4 + 1, Protocols.V1_20_3));
        assertFalse(Translation.follows(Protocols.V1_20, Protocols.V1_19_4));
        assertTrue(Translation.follows(Protocols.V1_20_3, Protocols.V26_4));
        assertTrue(Translation.follows(Protocols.V1_17, Protocols.V1_21));
        assertTrue(Translation.follows(Protocols.V1_16_2, Protocols.V1_21));
        assertFalse(Translation.follows(Protocols.V1_16_2 - 1, Protocols.V1_21));
        assertTrue(Translation.follows(Protocols.V1_21_2, Protocols.V1_21_11));
        assertTrue(Translation.follows(Protocols.V1_21_2, Protocols.V26_4));
    }

    @Test
    void whatOfItsItemsAClientHasAsAttributes() {
        int[] since121 = {ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED,
                ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY, ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY,
                ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED};
        for (int attribute : since121) {
            assertFalse(Protocols.hasAttribute(Protocols.V1_20_5, attribute));
            assertTrue(Protocols.hasAttribute(Protocols.V1_21, attribute));
        }
        assertTrue(Protocols.hasAttribute(Protocols.V1_20_5, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT));
        assertFalse(Protocols.hasAttribute(Protocols.V1_20_3, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT));
        assertTrue(Protocols.hasAttribute(Protocols.V1_20_3, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED));
        assertFalse(Protocols.hasAttribute(Protocols.V1_21_11, ConnectionEvents.ATTRIBUTE_AIR_DRAG));
        assertTrue(Protocols.hasAttribute(Protocols.V26_2, ConnectionEvents.ATTRIBUTE_AIR_DRAG));
    }
}
