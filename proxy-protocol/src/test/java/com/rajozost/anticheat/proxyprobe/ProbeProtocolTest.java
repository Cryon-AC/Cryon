package com.rajozost.anticheat.proxyprobe;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import java.security.SecureRandom;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProbeProtocolTest {

    private static final String SECRET = "abcdefghijkmnopqrstuvwxyz234567";
    private static final UUID PLAYER = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");

    @Test
    void requestRoundTripsItsNonce() {
        byte[] req = ProbeProtocol.request(-1234567890123L);
        assertTrue(ProbeProtocol.isRequest(req));
        assertEquals(-1234567890123L, ProbeProtocol.nonce(req));
        assertFalse(ProbeProtocol.isRequest(new byte[3]));
    }

    @Test
    void signedReplyVerifiesOnlyForTheSameSecretPlayerAndNonce() {
        Mac proxy = ProbeProtocol.mac(SECRET);
        Mac backend = ProbeProtocol.mac(SECRET);
        byte[] reply = ProbeProtocol.reply(proxy, PLAYER, 42L, ProbeProtocol.ACKED);
        assertTrue(ProbeProtocol.isReply(reply));
        assertEquals(ProbeProtocol.ACKED, ProbeProtocol.verifyReply(backend, PLAYER, 42L, reply));
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyReply(backend, PLAYER, 43L, reply));
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyReply(backend, UUID.randomUUID(), 42L, reply));
        assertEquals(ProbeProtocol.INVALID,
                ProbeProtocol.verifyReply(ProbeProtocol.mac(SECRET + "x"), PLAYER, 42L, reply));
    }

    @Test
    void aClientCannotTurnQueuedIntoAcked() {
        Mac mac = ProbeProtocol.mac(SECRET);
        byte[] reply = ProbeProtocol.reply(mac, PLAYER, 7L, ProbeProtocol.QUEUED);
        assertEquals(ProbeProtocol.QUEUED, ProbeProtocol.verifyReply(mac, PLAYER, 7L, reply));
        reply[10] = ProbeProtocol.ACKED;
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyReply(mac, PLAYER, 7L, reply));
        reply[10] = 9;
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyReply(mac, PLAYER, 7L, reply));
    }

    @Test
    void shortSecretsAreRefusedAndNewOnesAreLongEnough() {
        assertThrows(IllegalArgumentException.class, () -> ProbeProtocol.mac("short"));
        assertFalse(ProbeProtocol.validSecret(null));
        String s = ProbeProtocol.newSecret(new SecureRandom());
        assertTrue(ProbeProtocol.validSecret(s));
        assertEquals(32, s.length());
    }

    @Test
    void rttReplyCarriesBothRoundTripsAndCannotBeTamperedWith() {
        Mac mac = ProbeProtocol.mac(SECRET);
        byte[] req = ProbeProtocol.rttRequest(99L);
        assertTrue(ProbeProtocol.isRttRequest(req));
        assertFalse(ProbeProtocol.isRequest(req));
        byte[] reply = ProbeProtocol.rttReply(mac, PLAYER, 99L, ProbeProtocol.ACKED, 12_345L, 87L);
        assertFalse(ProbeProtocol.isReply(reply));
        assertEquals(ProbeProtocol.ACKED, ProbeProtocol.verifyRttReply(mac, PLAYER, 99L, reply));
        assertEquals(12_345L, ProbeProtocol.clientRttMicros(reply));
        assertEquals(87L, ProbeProtocol.backendRttMicros(reply));
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyRttReply(mac, PLAYER, 98L, reply));
        reply[14]++;
        assertEquals(ProbeProtocol.INVALID, ProbeProtocol.verifyRttReply(mac, PLAYER, 99L, reply));
    }
}
