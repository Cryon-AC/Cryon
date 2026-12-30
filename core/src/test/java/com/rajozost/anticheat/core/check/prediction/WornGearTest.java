package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.Worn;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** What a modern client reads off its armor, and for how long a change of it is on its way. */
class WornGearTest {

    private final WornGear gear = new WornGear();
    private final OwnTraits own = new OwnTraits();
    private final LatencyTracker latency = new LatencyTracker();

    private OwnTraits wears(int protocol, int worn, long tick, long acked) {
        own.sneakSpeed = 0.5F;
        own.waterEfficiency = 0.25F;
        gear.load(own, protocol, worn, tick, acked, latency);
        return own;
    }

    @Test
    void aClientBefore121ReadsTheEnchantmentsOfItsArmor() {
        wears(Protocols.V1_20_5, Worn.of(true, 2, 3, 2), 1L, 0L);
        assertTrue(own.leatherBoots);
        assertTrue(own.soulSpeed);
        assertEquals(0.6F, own.sneakSpeed);
        assertTrue(Float.isNaN(own.waterEfficiency));
        assertEquals(3, gear.depthStrider());
    }

    @Test
    void aLaterClientGetsThemAsAttributes() {
        wears(Protocols.V1_21, Worn.of(true, 2, 3, 2) | Worn.AQUA_AFFINITY, 1L, 0L);
        assertTrue(own.leatherBoots);
        assertTrue(own.unsure(Worn.LEATHER));
        // Not from its boots: on an older server ViaVersion tells it of the speed, and soul sand still slows it.
        assertFalse(own.soulSpeed);
        assertFalse(own.unsure(Worn.SOUL_SPEED));
        assertFalse(own.aquaAffinity);
        assertEquals(0.5F, own.sneakSpeed);
        assertEquals(0.25F, own.waterEfficiency);
    }

    @Test
    void levelsNoItemOfVanillaHasChangeNoMore() {
        wears(Protocols.V1_20_5, Worn.of(false, 255, 255, 255), 1L, 0L);
        assertEquals(1.0F, own.sneakSpeed);
        assertEquals(3, gear.depthStrider());
        wears(Protocols.V1_20_5, Worn.of(false, -1, -1, -1), 2L, 0L);
        assertEquals(0.3F, own.sneakSpeed);
        assertEquals(0, gear.depthStrider());
    }

    @Test
    void aChangeIsOnItsWayUntilTheClientAnsweredPastIt() {
        int leggings = Worn.of(false, 0, 0, 3);
        wears(Protocols.V1_20_5, leggings, 100L, 0L);
        assertTrue(own.unsure(Worn.SNEAK));
        assertFalse(own.unsure(Worn.LEATHER));
        wears(Protocols.V1_20_5, leggings, 101L, latency.sentSequence() + 1L);
        assertTrue(own.unsure(Worn.SNEAK));
        wears(Protocols.V1_20_5, leggings, 102L, latency.sentSequence() + 2L);
        assertFalse(own.unsure(Worn.SNEAK));
    }

    @Test
    void anotherChangeOnTheWayKeepsTheFirst() {
        wears(Protocols.V1_20_5, Worn.of(true, 0, 0, 0), 100L, 0L);
        wears(Protocols.V1_20_5, Worn.of(true, 1, 0, 0), 110L, 0L);
        assertTrue(own.unsure(Worn.LEATHER));
        assertTrue(own.unsure(Worn.SOUL_SPEED));
        wears(Protocols.V1_20_5, Worn.of(true, 1, 0, 0), 110L + TickReader.STRIDER_SETTLE, 0L);
        assertFalse(own.unsure(Worn.LEATHER));
        assertFalse(own.unsure(Worn.SOUL_SPEED));
    }
}
