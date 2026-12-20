package com.rajozost.anticheat.proxy;

import com.rajozost.anticheat.proxyprobe.PeerGuard;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Mac;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProbeServiceTest {

    private static final String SECRET = "abcdefghijkmnopqrstuvwxyz234567";
    private static final String HEADER = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid"
            + "  timeout inode\n";
    private static final long MS = 1_000_000L;

    @TempDir
    Path dir;

    private static class FakeAsker implements ProbeService.Asker {
        final UUID id = UUID.randomUUID();
        final InetSocketAddress client;
        final int port;
        final List<byte[]> answers = new ArrayList<>();

        FakeAsker(InetSocketAddress client, int port) {
            this.client = client;
            this.port = port;
        }

        @Override
        public UUID player() {
            return id;
        }

        @Override
        public InetSocketAddress client() {
            return client;
        }

        @Override
        public int localPort() {
            return port;
        }

        @Override
        public void answer(byte[] reply) {
            answers.add(reply);
        }
    }

    private ProbeService service(String tcp, String tcp6) throws IOException {
        Path a = dir.resolve("tcp");
        Path b = dir.resolve("tcp6");
        Files.write(a, (HEADER + tcp).getBytes(StandardCharsets.US_ASCII));
        Files.write(b, (HEADER + tcp6).getBytes(StandardCharsets.US_ASCII));
        // A guard that already saw two players online from their own addresses.
        PeerGuard direct = new PeerGuard(Arrays.asList("00112233445566778899aabbccddeeff", "direct"));
        return new ProbeService(SECRET, s -> { }, s -> { }, new String[]{a.toString(), b.toString()}, direct);
    }

    private static int status(FakeAsker asker, long nonce) {
        assertEquals(1, asker.answers.size());
        Mac mac = ProbeProtocol.mac(SECRET);
        return ProbeProtocol.verifyReply(mac, asker.id, nonce, asker.answers.get(0));
    }

    private static InetSocketAddress client() throws IOException {
        return new InetSocketAddress(InetAddress.getByName("203.0.113.7"), 51234);
    }

    @Test
    void keysMatchTheKernelsLittleEndianColumns() throws IOException {
        // 203.0.113.7 -> 07 71 00 CB, port 51234 -> C822
        assertArrayEquals(new String[]{"077100CB:C822", "0000000000000000FFFF0000077100CB:C822"},
                ProbeService.keys(client()));
    }

    @Test
    void anEmptySendQueueAnswersAckedAndAFullOneQueued() throws IOException {
        // Listener on 25577 (0x63E9). One client with nothing in flight, one with 0x1A0 bytes unacknowledged.
        InetSocketAddress other = new InetSocketAddress(InetAddress.getByName("198.51.100.9"), 40000);
        ProbeService service = service(
                "   0: 0A00000A:63E9 077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n"
                        + "   1: 0A00000A:63E9 096433C6:9C40 01 000001A0:00000000 01:00000014 00000000 0 0 2\n", "");
        FakeAsker acked = new FakeAsker(client(), 25577);
        FakeAsker queued = new FakeAsker(other, 25577);
        service.ask(acked, 11L);
        service.ask(queued, 12L);
        long now = System.nanoTime();
        service.tick(now);
        assertTrue(acked.answers.isEmpty(), "answered before the forwarded transaction could reach the socket");
        service.tick(now + 30 * MS);
        assertEquals(ProbeProtocol.ACKED, status(acked, 11L));
        assertEquals(ProbeProtocol.QUEUED, status(queued, 12L));
    }

    @Test
    void dualStackRowsAreFoundInTcp6() throws IOException {
        ProbeService service = service("", "   0: 00000000000000000000000000000000:63E9 "
                + "0000000000000000FFFF0000077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n");
        FakeAsker asker = new FakeAsker(client(), 25577);
        service.ask(asker, 5L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.ACKED, status(asker, 5L));
    }

    @Test
    void noProofWithoutTheClientsOwnEstablishedSocket() throws IOException {
        // Another listener's port, a closing socket (state 08), a loopback client and an HAProxy client (null).
        ProbeService service = service(
                "   0: 0A00000A:1F90 077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n"
                        + "   1: 0A00000A:63E9 096433C6:9C40 08 00000000:00000000 00:00000000 00000000 0 0 2\n"
                        + "   2: 0100007F:63E9 0100007F:D431 01 00000000:00000000 00:00000000 00000000 0 0 3\n", "");
        FakeAsker wrongPort = new FakeAsker(client(), 25577);
        FakeAsker closing = new FakeAsker(new InetSocketAddress(InetAddress.getByName("198.51.100.9"), 40000), 25577);
        FakeAsker loopback = new FakeAsker(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 54321), 25577);
        FakeAsker haproxy = new FakeAsker(null, 25577);
        service.ask(wrongPort, 1L);
        service.ask(closing, 2L);
        service.ask(loopback, 3L);
        service.ask(haproxy, 4L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.UNKNOWN, status(wrongPort, 1L));
        assertEquals(ProbeProtocol.UNKNOWN, status(closing, 2L));
        assertEquals(ProbeProtocol.UNKNOWN, status(loopback, 3L));
        assertEquals(ProbeProtocol.UNKNOWN, status(haproxy, 4L));
    }

    @Test
    void oneAddressForTwoAccountsIsAProxyInFront() throws IOException {
        // A host's TCP proxy without PROXY protocol: every player comes from its address and it acknowledges for them.
        ProbeService service = service(
                "   0: 0A00000A:63E9 077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n", "");
        FakeAsker first = new FakeAsker(client(), 25577);
        FakeAsker second = new FakeAsker(new InetSocketAddress(client().getAddress(), 51235), 25577);
        service.ask(first, 1L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.ACKED, status(first, 1L));
        service.ask(second, 2L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.UNKNOWN, status(second, 2L));
        first.answers.clear();
        service.ask(first, 3L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.UNKNOWN, status(first, 3L), "the first account is no longer judged either");
    }

    @Test
    void aRoundTripUnderOneMillisecondIsNotAPlayer() throws IOException {
        ProbeService service = service("", "");
        FakeAsker near = new FakeAsker(client(), 25577) {
            @Override
            public long clientRttMicros() {
                return 300L;
            }

            @Override
            public long backendRttMicros() {
                return 100L;
            }
        };
        service.askRtt(near, 7L);
        assertEquals(1, near.answers.size());
        Mac mac = ProbeProtocol.mac(SECRET);
        assertEquals(ProbeProtocol.UNKNOWN, ProbeProtocol.verifyRttReply(mac, near.id, 7L, near.answers.get(0)));
    }

    @Test
    void aFreshProxyWaitsForTwoPlayersFromTheirOwnAddresses() throws IOException {
        Path a = dir.resolve("tcp");
        Files.write(a, (HEADER + "   0: 0A00000A:63E9 077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n"
                + "   1: 0A00000A:63E9 096433C6:9C40 01 00000000:00000000 00:00000000 00000000 0 0 2\n")
                .getBytes(StandardCharsets.US_ASCII));
        Path b = dir.resolve("tcp6");
        Files.write(b, HEADER.getBytes(StandardCharsets.US_ASCII));
        ProbeService service = new ProbeService(SECRET, s -> { }, s -> { }, new String[]{a.toString(), b.toString()});
        FakeAsker alone = new FakeAsker(client(), 25577);
        service.ask(alone, 1L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.UNKNOWN, status(alone, 1L), "one player alone could be behind a host's proxy");
        FakeAsker other = new FakeAsker(new InetSocketAddress(InetAddress.getByName("198.51.100.9"), 40000), 25577);
        service.ask(other, 2L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.ACKED, status(other, 2L));
    }

    @Test
    void oneQuestionPerPlayerWaits() throws IOException {
        ProbeService service = service(
                "   0: 0A00000A:63E9 077100CB:C822 01 00000000:00000000 00:00000000 00000000 0 0 1\n", "");
        FakeAsker asker = new FakeAsker(client(), 25577);
        service.ask(asker, 1L);
        service.ask(asker, 2L);
        service.tick(System.nanoTime() + 30 * MS);
        assertEquals(ProbeProtocol.ACKED, status(asker, 1L));
    }

    @Test
    void theSecretIsCreatedOnceAndKept() throws IOException {
        String first = ProbeConfig.secret(dir.resolve("cfg"), s -> { });
        assertTrue(ProbeProtocol.validSecret(first));
        assertEquals(first, ProbeConfig.secret(dir.resolve("cfg"), s -> { }));
    }

    @Test
    void versionQuestionIsAnsweredWithTheClientsOwnProtocol() throws IOException {
        ProbeService service = service("", "");
        FakeAsker modern = new FakeAsker(client(), 25577) {
            @Override
            public int protocol() {
                return 769;
            }
        };
        service.askVersion(modern, 9L);
        assertEquals(1, modern.answers.size());
        assertEquals(769, ProbeProtocol.verifyVersionReply(ProbeProtocol.mac(SECRET), modern.id, 9L,
                modern.answers.get(0)));
        // A proxy that does not know the version stays silent: the backend waits and then judges the connection.
        FakeAsker unknown = new FakeAsker(client(), 25577);
        service.askVersion(unknown, 10L);
        assertTrue(unknown.answers.isEmpty());
    }
}
