package com.rajozost.anticheat.proxy;

import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TcpRttTest {

    public static final class Info {
        public long rtt() {
            return 23_456L;
        }
    }

    public static final class Channel {
        final InetSocketAddress remote;

        Channel(InetSocketAddress remote) {
            this.remote = remote;
        }

        public Info tcpInfo() {
            return new Info();
        }

        public InetSocketAddress remoteAddress() {
            return remote;
        }
    }

    public static final class Wrapper {
        final Channel channel;

        Wrapper(Channel channel) {
            this.channel = channel;
        }

        public Channel getHandle() {
            return channel;
        }
    }

    /** BungeeCord's shape. */
    public static final class UserConnection {
        final Wrapper ch;

        UserConnection(Wrapper ch) {
            this.ch = ch;
        }

        public Wrapper getCh() {
            return ch;
        }
    }

    /** Velocity's shape. */
    public static final class ConnectedPlayer {
        final Velocity connection;

        ConnectedPlayer(Velocity connection) {
            this.connection = connection;
        }

        public Velocity getConnection() {
            return connection;
        }
    }

    public static final class Velocity {
        final Channel channel;

        Velocity(Channel channel) {
            this.channel = channel;
        }

        public Channel getChannel() {
            return channel;
        }
    }

    private static final InetSocketAddress CLIENT = new InetSocketAddress("203.0.113.7", 51234);

    @Test
    void readsTheRoundTripThroughBothProxiesShapes() {
        assertEquals(23_456L, TcpRtt.micros(new UserConnection(new Wrapper(new Channel(CLIENT))), CLIENT));
        assertEquals(23_456L, TcpRtt.micros(new ConnectedPlayer(new Velocity(new Channel(CLIENT))), CLIENT));
        assertEquals(23_456L, TcpRtt.micros(new ConnectedPlayer(new Velocity(new Channel(CLIENT))), null));
    }

    @Test
    void anotherPeerOrAnUnknownShapeGivesNothing() {
        InetSocketAddress shield = new InetSocketAddress("198.51.100.1", 40000);
        assertEquals(-1L, TcpRtt.micros(new UserConnection(new Wrapper(new Channel(shield))), CLIENT));
        assertEquals(-1L, TcpRtt.micros("not a connection", null));
        assertEquals(-1L, TcpRtt.micros(null, null));
    }

    @Test
    void askRttAnswersSignedWithBothRoundTripsOrUnknown() {
        // A proxy that already saw two players online from their own addresses.
        ProbeService service = new ProbeService("abcdefghijkmnopqrstuvwxyz234567", s -> { }, s -> { },
                new String[]{"/proc/net/tcp", "/proc/net/tcp6"}, new com.rajozost.anticheat.proxyprobe.PeerGuard(
                java.util.Arrays.asList("00112233445566778899aabbccddeeff", "direct")));
        List<byte[]> answers = new ArrayList<>();
        UUID id = UUID.randomUUID();
        long[] client = {15_000L};
        ProbeService.Asker asker = new ProbeService.Asker() {
            public UUID player() {
                return id;
            }

            public InetSocketAddress client() {
                return CLIENT;
            }

            public int localPort() {
                return 25565;
            }

            public void answer(byte[] reply) {
                answers.add(reply);
            }

            public long clientRttMicros() {
                return client[0];
            }

            public long backendRttMicros() {
                return 40L;
            }
        };
        service.askRtt(asker, 5L);
        client[0] = -1L;
        service.askRtt(asker, 6L);
        javax.crypto.Mac mac = ProbeProtocol.mac("abcdefghijkmnopqrstuvwxyz234567");
        assertEquals(ProbeProtocol.ACKED, ProbeProtocol.verifyRttReply(mac, id, 5L, answers.get(0)));
        assertEquals(15_000L, ProbeProtocol.clientRttMicros(answers.get(0)));
        assertEquals(40L, ProbeProtocol.backendRttMicros(answers.get(0)));
        assertEquals(ProbeProtocol.UNKNOWN, ProbeProtocol.verifyRttReply(mac, id, 6L, answers.get(1)));
    }
}
