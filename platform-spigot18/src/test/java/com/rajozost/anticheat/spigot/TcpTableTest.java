package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TcpTableTest {

    private static final String TITLE =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n";

    @TempDir
    Path dir;

    private static InetSocketAddress at(String address, int port) throws IOException {
        return new InetSocketAddress(InetAddress.getByName(address), port);
    }

    private String file(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, text.getBytes(StandardCharsets.US_ASCII));
        return file.toString();
    }

    /** A connection to this end of the kind the other is, as {@link #line} has it. */
    private static TcpTable.Row row(InetSocketAddress peer) throws IOException {
        return new TcpTable.Row(at(peer.getAddress() instanceof java.net.Inet4Address ? "127.0.0.1" : "2001:db8::2",
                25_565), peer);
    }

    private static String line(int n, String remote, String state, String queued, int rto) {
        String own = remote.length() == 13 ? "0100007F" : remote.startsWith("0000") ? "0000000000000000FFFF00000100007F"
                : "B80D0120000000000000000002000000";
        return line(n, own + ":63DD", remote, state, queued, rto);
    }

    private static String line(int n, String own, String remote, String state, String queued, int rto) {
        return String.format("%4d: %s %s %s %s:00000000 01:00000014 00000000  1000        0 48213%d 2"
                + " 0000000000000000 %d 4 30 10 -1%40s\n", n, own, remote, state, queued, n, rto, "");
    }

    @Test
    void columnsAreTheKernelsSpelling() throws IOException {
        assertEquals(Arrays.asList("0702000A:C350", "0000000000000000FFFF00000702000A:C350"),
                Arrays.asList(TcpTable.columns(at("10.0.2.7", 50_000))));
        assertEquals(Arrays.asList("B80D0120000000000000000001000000:00FF"),
                Arrays.asList(TcpTable.columns(at("2001:db8::1", 255))));
    }

    @Test
    void readsTheQueueTheTimeoutAndTheWindowOfTheConnectionsAskedFor() throws IOException {
        String v4 = file("tcp", TITLE + line(0, "00000000:0000", "0A", "00000000", 100)
                + line(1, "0702000A:C350", "01", "000005A8", 22) + line(2, "0802000A:C350", "06", "00000010", 22)
                + line(3, "0702000A:C351", "01", "00000000", 21));
        String v6 = file("tcp6", TITLE + line(0, "0000000000000000FFFF00000902000A:0010", "01", "7FFFFFFF", 304)
                + line(1, "B80D0120000000000000000001000000:00FF", "01", "0000000A", 20));
        List<TcpTable.Row> rows = Arrays.asList(row(at("10.0.2.7", 50_000)),
                row(at("10.0.2.8", 50_000)), row(at("10.0.2.9", 16)),
                row(at("2001:db8::1", 255)), row(at("10.0.2.7", 50_001)),
                row(at("10.0.2.7", 50_002)));
        try (TcpTable table = new TcpTable(v4, v6, dir.resolve("none").toString())) {
            for (int again = 0; again < 2; again++) {
                table.read(rows);
                assertEquals("[1448 22 10, -1 -1 -1, 2147483647 304 10, 10 20 10, 0 21 10, -1 -1 -1]", text(rows));
            }
            // Longer than one read's buffer; the row is then gone.
            StringBuilder many = new StringBuilder(TITLE);
            for (int i = 0; i < 2_000; i++) {
                many.append(line(i, String.format("0302000A:%04X", i), "01", "00000001", 23));
            }
            file("tcp", many.toString());
            rows = Arrays.asList(row(at("10.0.2.7", 50_000)), row(at("10.0.2.3", 1_999)));
            table.read(rows);
            assertEquals("[-1 -1 -1, 1 23 10]", text(rows));
        }
    }

    /** The same port at the other end, two servers on this machine: each has its own, whichever line comes last. */
    @Test
    void aConnectionToAnotherServerHereIsNotThePlayers() throws IOException {
        String mine = line(0, "0100007F:63DD", "0702000A:C350", "01", "00000022", 45);
        String other = line(1, "0100007F:63DE", "0702000A:C350", "01", "00000011", 25);
        for (String text : new String[]{mine + other, other + mine}) {
            List<TcpTable.Row> rows = Arrays.asList(row(at("10.0.2.7", 50_000)),
                    new TcpTable.Row(at("127.0.0.1", 25_566), at("10.0.2.7", 50_000)),
                    new TcpTable.Row(at("127.0.0.2", 25_565), at("10.0.2.7", 50_000)));
            try (TcpTable table = new TcpTable(file("tcp", TITLE + text))) {
                table.read(rows);
                assertEquals("[34 45 10, 17 25 10, -1 -1 -1]", text(rows));
            }
        }
    }

    private static String text(List<TcpTable.Row> rows) {
        StringBuilder text = new StringBuilder();
        for (TcpTable.Row row : rows) {
            text.append(text.length() == 0 ? "" : ", ").append(row.queuedBytes).append(' ').append(row.rtoTicks)
                    .append(' ').append(row.window);
        }
        return "[" + text + "]";
    }
}
