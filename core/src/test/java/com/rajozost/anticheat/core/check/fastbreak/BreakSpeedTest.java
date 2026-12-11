package com.rajozost.anticheat.core.check.fastbreak;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BreakSpeed against vanilla 1.8.9 break times (1 / damage per tick, rounded up), tool by tool. */
class BreakSpeedTest {

    private static final int HAND = 0;
    private static final int WOOD_PICK = 270;
    private static final int STONE_PICK = 274;
    private static final int IRON_PICK = 257;
    private static final int DIAMOND_PICK = 278;
    private static final int GOLD_PICK = 285;
    private static final int WOOD_SHOVEL = 269;
    private static final int IRON_SHOVEL = 256;
    private static final int DIAMOND_AXE = 279;
    private static final int GOLD_AXE = 286;
    private static final int STONE_SWORD = 272;
    private static final int SHEARS = 359;

    private static int ticks(int block, int item, int efficiency) {
        double d = BreakSpeed.damage(block, item, efficiency);
        return (int) Math.ceil(1.0D / d - 1.0e-4D);
    }

    @Test
    void pickaxeTiersOnStoneAndOres() {
        assertEquals(150, ticks(1, HAND, 0), "stone by hand: 7.5 s");
        assertEquals(23, ticks(1, WOOD_PICK, 0), "stone, wooden pickaxe: 1.15 s");
        assertEquals(4, ticks(1, GOLD_PICK, 0), "stone, golden pickaxe: 0.2 s");
        assertEquals(2, ticks(1, DIAMOND_PICK, 5), "stone, Efficiency V diamond: 0.1 s");
        assertEquals(15, ticks(56, IRON_PICK, 0), "diamond ore, iron pickaxe: 0.75 s");
        assertEquals(75, ticks(56, STONE_PICK, 0), "diamond ore, stone pickaxe cannot harvest");
        assertEquals(188, ticks(49, DIAMOND_PICK, 0), "obsidian, diamond pickaxe: 9.4 s");
        assertTrue(ticks(49, IRON_PICK, 0) > 800, "obsidian, iron pickaxe cannot harvest");
        assertFalse(BreakSpeed.canHarvest(15, GOLD_PICK), "iron ore needs stone or better");
        assertTrue(BreakSpeed.canHarvest(15, STONE_PICK));
        assertFalse(BreakSpeed.canHarvest(1, HAND));
        assertFalse(BreakSpeed.canHarvest(1, DIAMOND_AXE));
    }

    @Test
    void axeShovelSwordAndShears() {
        assertEquals(8, ticks(17, DIAMOND_AXE, 0), "log, diamond axe: 0.4 s");
        assertEquals(3, ticks(3, IRON_SHOVEL, 0), "dirt, iron shovel: 0.15 s");
        assertEquals(20, ticks(80, HAND, 0), "snow block by hand: 1 s");
        assertEquals(3, ticks(80, WOOD_SHOVEL, 0), "snow block, wooden shovel: 0.15 s");
        assertEquals(8, ticks(30, STONE_SWORD, 0), "web, sword: 0.4 s");
        assertEquals(8, ticks(30, SHEARS, 0), "web, shears: 0.4 s");
        assertEquals(400, ticks(30, HAND, 0), "web by hand: 20 s");
        assertEquals(5, ticks(35, SHEARS, 0), "wool, shears: 0.25 s");
        assertEquals(4, ticks(18, STONE_SWORD, 0), "leaves, sword: 0.2 s");
        assertEquals(1, ticks(18, SHEARS, 0), "leaves, shears: at once");
        assertEquals(1.0F, BreakSpeed.strength(1, SHEARS));
        assertEquals(1.0F, BreakSpeed.strength(1, STONE_SWORD));
        assertEquals(1.0F, BreakSpeed.strength(1, IRON_SHOVEL));
        assertEquals(12.0F, BreakSpeed.strength(5, GOLD_AXE), "planks");
        assertEquals(1.0F, BreakSpeed.strength(1, GOLD_AXE));
        assertTrue(BreakSpeed.canHarvest(80, IRON_SHOVEL));
        assertFalse(BreakSpeed.canHarvest(30, IRON_SHOVEL));
    }

    @Test
    void efficiencyOnlyWithTheRightTool() {
        assertEquals(BreakSpeed.damage(1, DIAMOND_AXE, 0), BreakSpeed.damage(1, DIAMOND_AXE, 5));
        assertTrue(BreakSpeed.damage(17, DIAMOND_AXE, 3) > BreakSpeed.damage(17, DIAMOND_AXE, 0));
    }

    @Test
    void unknownAndOutOfRangeBlocksAreNaN() {
        assertTrue(Double.isNaN(BreakSpeed.damage(0, HAND, 0)));
        assertTrue(Double.isNaN(BreakSpeed.damage(-1, HAND, 0)));
        assertTrue(Double.isNaN(BreakSpeed.damage(100_000, HAND, 0)));
    }
}
