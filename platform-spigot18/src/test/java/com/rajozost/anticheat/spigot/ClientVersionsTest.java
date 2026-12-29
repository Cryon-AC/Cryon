package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientVersionsTest {

    @Test
    void startupLogNamesTheSetup() {
        assertTrue(ClientVersions.setupText(false, true).contains("ViaVersion runs on this server"));
        assertTrue(ClientVersions.setupText(false, false).contains("only clients of its own version can join"));
        String proxy = ClientVersions.setupText(true, false);
        assertTrue(proxy.contains("behind a proxy"), proxy);
        assertTrue(proxy.contains("send-player-details"), proxy);
        assertTrue(ClientVersions.setupText(true, true).contains("with ViaVersion on this server too"));
    }
}
