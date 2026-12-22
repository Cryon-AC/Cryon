package com.rajozost.anticheat.spigot.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import org.junit.jupiter.api.Test;

class ServerEnginesTest {

    @Test
    void a18ServerGetsTheLegacyEngine() {
        ServerEngine engine = ServerEngines.select(47);
        assertTrue(engine instanceof LegacyEngine);
        assertEquals(47, engine.protocol());
    }

    @Test
    void otherServersAreRefusedUntilTheirEngineExists() {
        assertNull(ServerEngines.select(767)); // 1.21
        assertNull(ServerEngines.select(340)); // 1.12.2
        assertNull(ServerEngines.select(-1)); // PacketEvents could not tell
    }
}
