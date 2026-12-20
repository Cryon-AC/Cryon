package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientVersionsTest {

    @Test
    void startupLogNamesTheSetup() {
        assertTrue(ClientVersions.setupText(false, true, false).contains("ViaVersion runs on this server"));
        assertTrue(ClientVersions.setupText(false, false, false).contains("only 1.8 clients can join"));
        String proxy = ClientVersions.setupText(true, false, false);
        assertTrue(proxy.contains("behind a proxy"), proxy);
        assertTrue(proxy.contains("send-player-details"), proxy);
        assertTrue(ClientVersions.setupText(true, true, true).contains("with ViaVersion on this server too"));
        assertTrue(ClientVersions.setupText(true, false, true).contains("AntiCheat189-Proxy's signed answer"));
    }
}
