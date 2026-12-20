package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BlockStatesTest {

    private static final int DOOR = 64 << 4 | 1;
    private static final int OPEN = DOOR | 4;

    @Test
    void twoStatesRoundTrip() {
        int s = BlockStates.either(OPEN, DOOR);
        assertTrue(BlockStates.twoStates(s));
        assertEquals(OPEN, BlockStates.first(s));
        assertEquals(DOOR, BlockStates.second(s));
        // With air: the OR_AIR form, air second.
        int a = BlockStates.either(0, 1 << 4);
        assertEquals(1 << 4 | BlockStates.OR_AIR, a);
        assertEquals(1 << 4, BlockStates.first(a));
        assertEquals(0, BlockStates.second(a));
        assertEquals(1 << 4 | BlockStates.OR_AIR, BlockStates.either(1 << 4, 0));
        // One state, an unknown one.
        assertEquals(DOOR, BlockStates.either(DOOR, DOOR));
        assertFalse(BlockStates.twoStates(DOOR));
        assertEquals(BlockStates.UNKNOWN, BlockStates.either(DOOR, BlockStates.UNKNOWN));
        assertEquals(BlockStates.UNKNOWN, BlockStates.either(BlockStates.UNKNOWN, DOOR));
        assertFalse(BlockStates.twoStates(BlockStates.UNKNOWN));
        assertEquals(DOOR, BlockStates.first(DOOR));
        assertEquals(0, BlockStates.second(DOOR));
    }

    @Test
    void aLegacyClientSeesBothStatesMapped() {
        // Iron trapdoor (1.8) is a wooden trapdoor on a 1.7 client.
        int s = LegacyBlocks.map(BlockStates.either(167 << 4 | 4, 167 << 4));
        assertEquals(96 << 4 | 4, BlockStates.first(s));
        assertEquals(96 << 4, BlockStates.second(s));
        // Both the same once mapped: one state.
        assertEquals(1 << 4, LegacyBlocks.map(1 << 4));
    }

    @Test
    void every18BlockHasAShapeButTheMovingPiston() {
        // Ids 198+ and invalid metas are air on both sides (Block.BLOCK_STATE_IDS has no such state); the moving
        // piston (36) is decided by the piston cells.
        for (int id = 0; id < 198; id++) {
            assertEquals(id != 36, BlockShapes.known(id), "id " + id);
        }
    }
}
