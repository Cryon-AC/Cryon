package com.rajozost.anticheat.core.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTableTest {

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] SLAB = {0, 0, 0, 1, 0.5, 1};
    private static final double[] NOTHING = {};

    private final BlockTable.Builder builder = new BlockTable.Builder();

    private int add(double[] boxes, double[] outline, float friction, int fluid, int traits) {
        return builder.add(boxes, outline, friction, 1.0F, 1.0F, fluid, traits);
    }

    @Test
    void equalBlocksShareAState() {
        int stone = add(CUBE, CUBE, 0.6F, 0, 0);
        assertEquals(BlockTable.FIRST, stone);
        assertEquals(stone, add(CUBE.clone(), CUBE.clone(), 0.6F, 0, 0));
        int ice = add(CUBE, CUBE, 0.98F, 0, 0);
        int slab = add(SLAB, SLAB, 0.6F, 0, BlockTable.JOINS);
        int wet = add(SLAB, SLAB, 0.6F, 8, BlockTable.JOINS);
        BlockTable table = builder.build();
        assertEquals(4, table.size());
        assertTrue(table.fullCube(stone) && table.is(stone, BlockTable.OUTLINE_CUBE));
        assertEquals(0.98F, table.friction(ice));
        assertFalse(table.fullCube(slab));
        assertArrayEquals(SLAB, table.boxes(slab));
        assertTrue(table.is(wet, BlockTable.JOINS));
        assertEquals(8, table.fluid(wet) & BlockTable.AMOUNT);
    }

    /** Whatever a player neither touches nor sees is air to every reader. */
    @Test
    void nothingIsAir() {
        assertEquals(0, add(NOTHING, NOTHING, 0.6F, 0, BlockTable.REPLACEABLE));
        assertTrue(add(NOTHING, SLAB, 0.6F, 0, 0) >= BlockTable.FIRST, "a flower stops the crosshair");
        assertTrue(add(NOTHING, NOTHING, 0.6F, 8, 0) >= BlockTable.FIRST, "water");
    }

    @Test
    void theShapeOfAnUnsureBlockIsLeftOut() {
        int shulker = add(CUBE, CUBE, 0.6F, 0, BlockTable.UNSURE);
        BlockTable table = builder.build();
        assertFalse(table.fullCube(shulker));
        assertFalse(table.is(shulker, BlockTable.OUTLINE_CUBE));
        assertEquals(0, table.boxes(shulker).length);
    }

    @Test
    void facingLiesBesideTheTraits() {
        int traits = BlockTable.LADDER | BlockTable.CLIMBABLE | BlockTable.JOINS;
        int[] states = new int[6];
        for (int d = 0; d < 6; d++) {
            states[d] = add(SLAB, SLAB, 0.6F, 0, traits | BlockTable.Builder.facing(d));
        }
        BlockTable table = builder.build();
        for (int d = 0; d < 6; d++) {
            assertEquals(d, table.facing(states[d]));
            assertTrue(table.is(states[d], BlockTable.JOINS));
        }
    }

    /** {@link BlockStates#either} has thirteen bits for the second state. */
    @Test
    void aFullTableKnowsNoMore() {
        for (int i = 0; i < BlockTable.MAX; i++) {
            assertEquals(BlockTable.FIRST + i, add(CUBE, CUBE, i, 0, 0));
        }
        assertEquals(BlockStates.UNKNOWN, add(CUBE, CUBE, -1, 0, 0));
        assertEquals(BlockTable.FIRST + 7, add(CUBE, CUBE, 7, 0, 0));
        assertTrue(BlockTable.holds(BlockTable.FIRST + BlockTable.MAX - 1));
        assertFalse(BlockTable.holds(BlockTable.FIRST + BlockTable.MAX));
    }
}
