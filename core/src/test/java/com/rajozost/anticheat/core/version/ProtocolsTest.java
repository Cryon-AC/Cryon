package com.rajozost.anticheat.core.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProtocolsTest {

    @Test
    void namesEveryRelease() {
        assertEquals("1.7.6-1.7.10", Protocols.name(5));
        assertEquals("1.8.x", Protocols.name(47));
        assertEquals("1.12.2", Protocols.name(340));
        assertEquals("1.16.4-1.16.5", Protocols.name(754));
        assertEquals("1.21.4", Protocols.name(769));
        assertEquals("26.4.1", Protocols.name(779));
        assertEquals("protocol 9999", Protocols.name(9999));
        assertEquals("an unknown version", Protocols.name(Protocols.UNKNOWN));
    }

    @Test
    void everyListedNumberIsFoundInOrder() {
        int previous = -1;
        for (int p = 0; p < 1000; p++) {
            if (Protocols.known(p)) {
                assertTrue(p > previous);
                previous = p;
                assertFalse(Protocols.name(p).startsWith("protocol "), "" + p);
            }
        }
        assertEquals(779, previous);
    }

    @Test
    void families() {
        assertTrue(Protocols.legacy(4));
        assertTrue(Protocols.legacy(5));
        assertFalse(Protocols.legacy(47));
        assertFalse(Protocols.newerThan18(47));
        assertTrue(Protocols.newerThan18(Protocols.V1_9));
        assertTrue(Protocols.newerThan18(100_000));
        assertFalse(Protocols.newerThan18(Protocols.UNKNOWN));
    }

    /** Boundaries read from the decompiled vanilla clients (docs/CLIENT-1.9.md); 1.8 and 1.7 keep their facts. */
    @Test
    void clientFactsChangeAtTheReleasesThatChangedThem() {
        assertEquals((double) 0.1F, Protocols.pickBorder(47));
        assertEquals((double) 0.1F, Protocols.pickBorder(5));
        assertEquals(0.0D, Protocols.pickBorder(107));
        assertEquals((double) (1.62F - 0.08F), Protocols.sneakEyeHeight(47));
        assertEquals((double) (1.62F - 0.08F), Protocols.sneakEyeHeight(404));
        assertEquals((double) 1.27F, Protocols.sneakEyeHeight(477));
        assertFalse(Protocols.swims(340));
        assertTrue(Protocols.swims(393));
        assertFalse(Protocols.flyingShiftStands(404));
        assertTrue(Protocols.flyingShiftStands(477));
        assertTrue(Protocols.picksWithHeadYaw(47));
        assertTrue(Protocols.picksWithHeadYaw(210));
        assertFalse(Protocols.picksWithHeadYaw(315));
        assertEquals(0, Protocols.lookFormula(340));
        assertEquals(1, Protocols.lookFormula(393));
        assertEquals(1, Protocols.lookFormula(773));
        assertEquals(2, Protocols.lookFormula(774));
        assertEquals(0.03D, Protocols.movementThreshold(47));
        assertEquals(0.03D, Protocols.movementThreshold(757));
        assertEquals(2.0E-4D, Protocols.movementThreshold(758));
        assertFalse(Protocols.skipsTicks(47, false));
        assertFalse(Protocols.skipsTicks(5, false));
        assertTrue(Protocols.skipsTicks(107, true));
        assertTrue(Protocols.skipsTicks(767, true));
        assertFalse(Protocols.skipsTicks(768, true));
        assertTrue(Protocols.skipsTicks(768, false));
        assertFalse(Protocols.skipsTicks(Protocols.UNKNOWN, false));
    }

    /** ViaVersion's serverbound enums: PLAYER_INPUT moved with the packets added before it. */
    @Test
    void playerInputIdPerRelease() {
        assertEquals(-1, Protocols.playerInputPacketId(47));
        assertEquals(-1, Protocols.playerInputPacketId(5));
        assertEquals(-1, Protocols.playerInputPacketId(767));
        assertEquals(0x28, Protocols.playerInputPacketId(768));
        assertEquals(0x29, Protocols.playerInputPacketId(769));
        assertEquals(0x29, Protocols.playerInputPacketId(770));
        for (int p = 771; p <= 774; p++) {
            assertEquals(0x2A, Protocols.playerInputPacketId(p), "protocol " + p);
        }
        for (int p = 775; p <= 779; p++) {
            assertEquals(0x2B, Protocols.playerInputPacketId(p), "protocol " + p);
        }
        assertEquals(-1, Protocols.playerInputPacketId(780));
        assertEquals(-1, Protocols.playerInputPacketId(Protocols.UNKNOWN));
    }
}
