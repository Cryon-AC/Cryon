package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class VersionGateTest {

    @Test
    void kicksOnlyKnownVersionsAbove18() {
        assertFalse(VersionGate.newerThan18(47), "1.8.x");
        assertFalse(VersionGate.newerThan18(5), "1.7.10");
        assertFalse(VersionGate.newerThan18(4), "1.7.2");
        assertFalse(VersionGate.newerThan18(-1), "unknown");
        assertTrue(VersionGate.newerThan18(107), "1.9");
        assertTrue(VersionGate.newerThan18(340), "1.12.2");
        assertTrue(VersionGate.newerThan18(769), "1.21.4");
        assertTrue(VersionGate.newerThan18(Integer.MAX_VALUE), "newer than PacketEvents knows");
    }

    @Test
    void keepsOutNewerVersionsAndUnknownOnesEachByItsOwnSetting() {
        assertTrue(VersionGate.keepsOut(769, true, false), "1.21.4 with kick");
        assertFalse(VersionGate.keepsOut(769, false, true), "1.21.4 without kick");
        assertTrue(VersionGate.keepsOut(-1, false, true), "unknown with kick-unknown");
        assertFalse(VersionGate.keepsOut(-1, true, false), "unknown without kick-unknown");
        assertFalse(VersionGate.keepsOut(47, true, true), "1.8.x always passes");
        assertFalse(VersionGate.keepsOut(5, true, true), "1.7.10 always passes (every check judges it)");
    }

    @Test
    void messageNamesTheVersion() {
        assertEquals("§cThis server only allows Minecraft 1.8.9 and 1.7.10.\n§7You joined with 1.20.4."
                + " Switch version and join again.", VersionGate.message(VersionGate.DEFAULT_MESSAGE, "1.20.4"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void configShipsTheGateOn() throws Exception {
        try (InputStream in = VersionGateTest.class.getResourceAsStream("/config.yml")) {
            Map<String, Object> section = (Map<String, Object>) ((Map<String, Object>) new Yaml().load(in))
                    .get("client-version");
            assertEquals(Boolean.TRUE, section.get("kick"));
            assertEquals(Boolean.TRUE, section.get("kick-unknown"));
            assertEquals(VersionGate.DEFAULT_MESSAGE, section.get("kick-message"));
        }
    }
}
