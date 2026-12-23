package com.rajozost.anticheat.live.net;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link LagProxy.Profile#fastRetransmit}: a packet lost on the way to the client holds the line as long as on Linux. */
class LagProxyLossTest {

    private static final int TICKS = 100;
    private static final int ONE_WAY_MS = 27;

    /** Linux 6.18, one packet per tick, 54 ms round trip: every loss held the line for 105 ms, a tick and a round trip. */
    @Test
    void aLostPacketHoldsATickAndARoundTrip() throws Exception {
        List<Double> holds = new ArrayList<>();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            LagProxy proxy = new LagProxy(server.getLocalPort(),
                    new LagProxy.Profile("test", ONE_WAY_MS, 0, 10.0D).fastRetransmit(), 7L);
            try (Socket client = new Socket(InetAddress.getLoopbackAddress(), proxy.port);
                 Socket accepted = server.accept()) {
                accepted.setTcpNoDelay(true);
                client.setSoTimeout(5_000);
                Thread writer = new Thread(() -> write(accepted));
                writer.start();
                DataInputStream in = new DataInputStream(client.getInputStream());
                boolean held = false;
                for (int i = 0; i < TICKS; i++) {
                    long written = in.readLong();
                    double late = (System.nanoTime() - written) / 1e6 - ONE_WAY_MS;
                    if (late > 25.0D && !held) {
                        holds.add(late);
                    }
                    held = late > 25.0D;
                }
                writer.join();
            } finally {
                proxy.close();
            }
        }
        Collections.sort(holds);
        // Three later packets would take 204 ms, a timeout 254 ms. The median: two losses in a row take a tick more.
        double median = holds.isEmpty() ? 0.0D : holds.get(holds.size() / 2);
        assertTrue(holds.size() >= 3 && median > 95.0D && median < 150.0D, holds.toString());
    }

    private static void write(Socket socket) {
        try {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            for (int i = 0; i < TICKS; i++) {
                out.writeLong(System.nanoTime());
                Thread.sleep(50L);
            }
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
