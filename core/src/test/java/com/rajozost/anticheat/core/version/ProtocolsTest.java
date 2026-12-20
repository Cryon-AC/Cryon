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
}
