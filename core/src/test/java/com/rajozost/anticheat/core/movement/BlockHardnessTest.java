package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BlockHardnessTest {

    @Test
    void instantBreaksFollowTheBestToolAndHaste() {
        assertFalse(BlockHardness.mayBreakAtStart(30, 1), "cobweb, even with Haste II");
        assertFalse(BlockHardness.mayBreakAtStart(1, -1), "stone: 38 / 1.5 / 30 < 1");
        assertTrue(BlockHardness.mayBreakAtStart(1, 0), "stone with Haste I and a golden Efficiency V pickaxe");
        assertTrue(BlockHardness.mayBreakAtStart(3, -1), "dirt");
        assertTrue(BlockHardness.mayBreakAtStart(31, -1), "tall grass (hardness 0)");
        assertFalse(BlockHardness.mayBreakAtStart(49, 1), "obsidian");
        assertFalse(BlockHardness.mayBreakAtStart(7, 10), "bedrock");
        assertFalse(BlockHardness.mayBreakAtStart(166, 10), "barrier");
        assertTrue(BlockHardness.mayBreakAtStart(250, -1), "unknown id: may");
    }
}
