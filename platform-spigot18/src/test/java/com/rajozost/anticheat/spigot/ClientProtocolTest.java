package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** {@link Session#clientProtocol}: a client newer than PacketEvents knows is not judged as an older one. */
class ClientProtocolTest {

    @Test
    void aReleasePacketEventsDoesNotKnowKeepsViaVersionsNumber() {
        int newer = ClientVersion.getLatest().getProtocolVersion() + 1;
        ClientVersion named = ClientVersion.getById(newer);
        assertEquals(ClientVersion.getLatest(), named, "PacketEvents names it as its newest");
        assertEquals(newer, Session.clientProtocol(named, () -> newer));
    }

    @Test
    void everyOtherClientKeepsPacketEventsWord() {
        assertEquals(-1, Session.clientProtocol(null, () -> 900));
        assertEquals(47, Session.clientProtocol(ClientVersion.V_1_8, () -> 900));
        assertEquals(Protocols.V1_21, Session.clientProtocol(ClientVersion.V_1_21, () -> -1));
        ClientVersion latest = ClientVersion.getLatest();
        assertEquals(latest.getProtocolVersion(), Session.clientProtocol(latest, () -> -1));
        assertEquals(latest.getProtocolVersion(), Session.clientProtocol(latest, latest::getProtocolVersion));
    }
}
