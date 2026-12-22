package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ViaVersion's version string: 5.2.1 is the first release whose 1.21.4+ swords block themselves. */
class ViaSwordBlockingTest {

    @Test
    void versionsFrom521() {
        assertTrue(ViaSwordBlocking.atLeast("5.2.1", 5, 2, 1));
        assertTrue(ViaSwordBlocking.atLeast("5.2.1-SNAPSHOT", 5, 2, 1));
        assertTrue(ViaSwordBlocking.atLeast("5.13.0", 5, 2, 1));
        assertTrue(ViaSwordBlocking.atLeast("5.3", 5, 2, 1));
        assertTrue(ViaSwordBlocking.atLeast("6.0.0", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast("5.2.0", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast("5.2", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast("4.10.2", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast("git-ViaVersion-5.13.0:abc", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast("", 5, 2, 1));
        assertFalse(ViaSwordBlocking.atLeast(null, 5, 2, 1));
    }

    @Test
    void noViaVersionNoFeatures() {
        assertEquals(0, ViaSwordBlocking.features(null));
    }
}
