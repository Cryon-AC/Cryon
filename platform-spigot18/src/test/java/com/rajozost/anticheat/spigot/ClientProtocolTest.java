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
        assertEquals(newer, ClientVersions.protocol(named, () -> newer));
    }

    @Test
    void aPatchThatPlaysAlikeIsItsRelease() {
        assertEquals(Protocols.V26_4, Protocols.rules(Protocols.V26_4 + 1), "26.4.1");
        assertEquals(Protocols.V26_4 + 2, Protocols.rules(Protocols.V26_4 + 2), "a release nobody has read");
        assertEquals(Protocols.V26_3, Protocols.rules(Protocols.V26_3));
    }

    @Test
    void everyOtherClientKeepsPacketEventsWord() {
        assertEquals(-1, ClientVersions.protocol(null, () -> 900));
        assertEquals(47, ClientVersions.protocol(ClientVersion.V_1_8, () -> 900));
        assertEquals(Protocols.V1_21, ClientVersions.protocol(ClientVersion.V_1_21, () -> -1));
        ClientVersion latest = ClientVersion.getLatest();
        assertEquals(latest.getProtocolVersion(), ClientVersions.protocol(latest, () -> -1));
        assertEquals(latest.getProtocolVersion(), ClientVersions.protocol(latest, latest::getProtocolVersion));
    }
}
