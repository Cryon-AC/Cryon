package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SocketLossTest {

    @TempDir
    Path dir;

    private String file(String count) throws IOException {
        Path file = dir.resolve("netstat");
        Files.write(file, ("TcpExt: SyncookiesSent TCPOFOQueue TCPOFODrop\nTcpExt: 7 " + count + " 9\n"
                + "IpExt: InNoRoutes InOctets\nIpExt: 0 123456\n").getBytes(StandardCharsets.US_ASCII));
        return file.toString();
    }

    @Test
    void theOrderHoldsSinceTheCountLastRose() throws IOException {
        try (SocketLoss loss = new SocketLoss(file("41"))) {
            assertEquals(Long.MAX_VALUE, loss.inOrderSince());
            long before = System.nanoTime();
            loss.read();
            long since = loss.inOrderSince();
            assertTrue(since - before >= 0);
            loss.read();
            assertEquals(since, loss.inOrderSince());
            file("1042");
            long rise = System.nanoTime();
            loss.read();
            assertTrue(loss.inOrderSince() - rise >= 0);
        }
    }

    /** What an earlier read left in the buffer is no answer. */
    @Test
    void aCutShortReadIsNoCount() throws IOException {
        try (SocketLoss loss = new SocketLoss(file("123"))) {
            loss.read();
            byte[] all = Files.readAllBytes(dir.resolve("netstat"));
            String text = new String(all, StandardCharsets.US_ASCII);
            int count = text.indexOf("123");
            for (int end = 0; end <= count + 3; end++) {
                Files.write(dir.resolve("netstat"), java.util.Arrays.copyOf(all, end));
                assertThrows(IOException.class, loss::read, "cut after " + end);
            }
            Files.write(dir.resolve("netstat"), all);
            loss.read();
        }
    }

    @Test
    void aKernelThatDoesNotCountIsNoted() throws IOException {
        Path other = dir.resolve("other");
        Files.write(other, "TcpExt: SyncookiesSent\nTcpExt: 0\n".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> new SocketLoss(other.toString()));
        assertThrows(IOException.class, () -> new SocketLoss(dir.resolve("none").toString()));
    }

    /** What the kernel gives in one read and never in two; a plain file cannot show it. */
    @Test
    void aKernelSettingIsReadInOneGo() throws IOException {
        String setting = "/proc/sys/net/ipv4/tcp_fin_timeout";
        assumeTrue(Files.exists(dir.getFileSystem().getPath(setting)), "Linux only");
        // Seconds, 60 unless someone changed it: more than the one digit that Files.readAllBytes gets.
        assertTrue(Integer.parseInt(SocketSampler.readOnce(setting).trim()) >= 10);
    }
}
