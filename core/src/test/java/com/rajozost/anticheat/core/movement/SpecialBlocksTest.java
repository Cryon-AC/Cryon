package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

class SpecialBlocksTest {

    @Test
    void scaffoldingHoldsOnlyFromAboveWithoutSneaking() {
        assertEquals(SpecialBlocks.SHAPE_SCAFFOLDING_STABLE, SpecialBlocks.scaffolding(65.0D, 64, false, 0, false));
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.scaffolding(65.0D, 64, true, 0, false), "sneaking sinks");
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.scaffolding(64.5D, 64, false, 0, false), "inside");
        assertEquals(SpecialBlocks.SHAPE_SCAFFOLDING_BOTTOM, SpecialBlocks.scaffolding(64.5D, 64, false, 3, true));
        assertEquals(SpecialBlocks.SHAPE_SCAFFOLDING_BOTTOM, SpecialBlocks.scaffolding(65.0D, 64, true, 3, true));
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.scaffolding(63.5D, 64, false, 3, true), "below it");
        // isAbove: feet strictly above the top minus 1.0E-5F.
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.scaffolding(65.0D - (double) 1.0E-5F, 64, false, 0, false));
    }

    @Test
    void powderSnow() {
        assertEquals(SpecialBlocks.SHAPE_POWDER_SNOW_FALLING, SpecialBlocks.powderSnow(3.0F, false, 70.0D, 64, false));
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.powderSnow(2.5F, false, 65.0D, 64, false));
        assertEquals(SpecialBlocks.SHAPE_FULL, SpecialBlocks.powderSnow(0.0F, true, 65.0D, 64, false));
        assertEquals(SpecialBlocks.SHAPE_NONE, SpecialBlocks.powderSnow(0.0F, true, 65.0D, 64, true), "sneaking sinks");
        assertTrue(SpecialBlocks.powderSnowClimbs(Protocols.V1_17, true, true));
        assertFalse(SpecialBlocks.powderSnowClimbs(Protocols.V1_17, true, false));
        assertFalse(SpecialBlocks.powderSnowClimbs(Protocols.V1_16, true, true));
        assertFalse(SpecialBlocks.sneakHoldsOnClimb(true, true));
        assertTrue(SpecialBlocks.sneakHoldsOnClimb(true, false));
    }

    @Test
    void soulSpeed() {
        assertEquals(0.4F, SpecialBlocks.soulSpeedFactor(Protocols.V1_16, 0.4F, 0, 0.0D));
        assertEquals(1.0F, SpecialBlocks.soulSpeedFactor(Protocols.V1_16, 0.4F, 1, 0.0D));
        assertEquals(1.0F, SpecialBlocks.soulSpeedFactor(Protocols.V1_21, 0.4F, 0, 1.0D), "1.21: the attribute decides");
        assertEquals(0.4F, SpecialBlocks.soulSpeedFactor(Protocols.V1_21, 0.4F, 3, 0.0D));
        assertEquals((double) (0.03F * (1.0F + 0.35F)), SpecialBlocks.soulSpeedBonus(Protocols.V1_16, 1));
        assertEquals((double) 0.0405F, SpecialBlocks.soulSpeedBonus(Protocols.V1_21, 1));
        assertEquals((double) (0.0405F + 0.0105F * 2.0F), SpecialBlocks.soulSpeedBonus(Protocols.V1_21, 3));
        assertEquals(0.0D, SpecialBlocks.soulSpeedBonus(Protocols.V1_21, 0));
    }
}
