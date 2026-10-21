package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class MetadataSpoofTest {

    private static final ShieldSettings ON = ShieldSettings.defaults();
    private static final ShieldSettings OFF = ShieldSettings.defaults().with(ShieldOption.HEALTH, false)
            .with(ShieldOption.EFFECTS, false);

    @Test
    void healthBecomesFixedPositiveValue() {
        assertEquals(MetadataSpoof.FAKE_HEALTH, MetadataSpoof.replacement(6, 3.5F, ON));
        assertEquals(MetadataSpoof.FAKE_HEALTH, MetadataSpoof.replacement(6, 0.01F, ON));
        assertEquals(true, MetadataSpoof.FAKE_HEALTH > 0.0F);
    }

    @Test
    void deadPlayerKeepsRealHealthForTheDeathAnimation() {
        Float zero = 0.0F;
        Float negative = -2.0F;
        assertSame(zero, MetadataSpoof.replacement(6, zero, ON));
        assertSame(negative, MetadataSpoof.replacement(6, negative, ON));
        Float nan = Float.NaN;
        assertSame(nan, MetadataSpoof.replacement(6, nan, ON));
    }

    @Test
    void unchangedValuesKeepTheirReference() {
        Float full = MetadataSpoof.FAKE_HEALTH;
        assertSame(full, MetadataSpoof.replacement(6, full, ON), "already the fake value: no re-encode needed");
        Float noAbsorption = 0.0F;
        assertSame(noAbsorption, MetadataSpoof.replacement(17, noAbsorption, ON));
    }

    @Test
    void absorptionAndPotionEntriesAreCleared() {
        assertEquals(0.0F, MetadataSpoof.replacement(17, 4.0F, ON));
        assertEquals(0, MetadataSpoof.replacement(7, 0x7FB3D4, ON));
        assertEquals((byte) 0, MetadataSpoof.replacement(8, (byte) 1, ON));
    }

    @Test
    void otherIndicesAndUnexpectedTypesPassThrough() {
        Byte flags = (byte) 0x20; // invisible
        assertSame(flags, MetadataSpoof.replacement(0, flags, ON));
        Byte arrows = (byte) 3;
        assertSame(arrows, MetadataSpoof.replacement(9, arrows, ON));
        Integer wrongType = 7;
        assertSame(wrongType, MetadataSpoof.replacement(6, wrongType, ON));
    }

    @Test
    void disabledOptionsPassEverythingThrough() {
        Float health = 3.0F;
        Integer color = 0x123456;
        assertSame(health, MetadataSpoof.replacement(6, health, OFF));
        assertSame(color, MetadataSpoof.replacement(7, color, OFF));
        ShieldSettings healthOnly = OFF.with(ShieldOption.HEALTH, true);
        assertSame(color, MetadataSpoof.replacement(7, color, healthOnly));
        assertEquals(MetadataSpoof.FAKE_HEALTH, MetadataSpoof.replacement(6, health, healthOnly));
    }
}
