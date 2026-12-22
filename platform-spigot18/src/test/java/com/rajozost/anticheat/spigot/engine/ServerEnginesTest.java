package com.rajozost.anticheat.spigot.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import org.junit.jupiter.api.Test;

class ServerEnginesTest {

    @Test
    void a18ServerGetsTheLegacyEngine() {
        for (boolean modernAllowed : new boolean[]{false, true}) {
            ServerEngine engine = ServerEngines.select(47, "1.8.8", modernAllowed);
            assertTrue(engine instanceof LegacyEngine);
            assertEquals(47, engine.protocol());
            assertTrue(engine.fullPlatform());
        }
    }

    @Test
    void modernServersNeedTheFlag() {
        assertNull(ServerEngines.select(774, "1.21.11", false));
        ServerEngine engine = ServerEngines.select(774, "1.21.11", true);
        assertEquals(ServerEngines.MODERN_ENGINE, engine.getClass().getName());
        assertEquals(774, engine.protocol());
        assertFalse(engine.fullPlatform());
        assertNull(engine.canary((short) -1));
        assertEquals(766, ServerEngines.select(766, "1.20.5", true).protocol());
    }

    @Test
    void otherServersAreRefused() {
        for (boolean modernAllowed : new boolean[]{false, true}) {
            assertNull(ServerEngines.select(765, "1.20.4", modernAllowed));
            assertNull(ServerEngines.select(340, "1.12.2", modernAllowed));
            assertNull(ServerEngines.select(-1, "?", modernAllowed)); // PacketEvents could not tell
        }
    }
}
