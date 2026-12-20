package com.rajozost.anticheat.spigot;

import com.sun.net.httpserver.HttpServer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /cryon report}: settings, reason cleaning, file retention and both upload kinds. */
class ReportServiceTest {

    @Test
    void settingsDefaultAndClamp() {
        ReportSettings d = ReportSettings.read(new YamlConfiguration());
        assertTrue(d.enabled);
        assertEquals(2, d.minutes);
        assertFalse(d.uploads(), "no URL: disk only");
        YamlConfiguration c = new YamlConfiguration();
        c.set("report.minutes", 99);
        c.set("report.max-kb-per-player", 1);
        c.set("report.upload-url", "http://example.invalid/hook");
        ReportSettings s = ReportSettings.read(c);
        assertEquals(10, s.minutes);
        assertEquals(256, s.maxKbPerPlayer);
        assertFalse(s.uploads(), "plain http is never used");
        assertTrue(s.badUrl());
        assertFalse(s.sameBuffer(d));
    }

    @Test
    void reasonLosesColoursControlCharactersAndNames() {
        String r = ReportService.cleanReason("\u00a7cReach \u0007on Alice42 and alice42x near BOB",
                new String[]{"Alice42", "Bob", "Al"});
        assertEquals("Reach on player and alice42x near player", r);
        assertEquals(120, ReportService.cleanReason(new String(new char[500]).replace('\0', 'a'), new String[0])
                .length());
        assertEquals("", ReportService.cleanReason(null, new String[0]));
    }

    @Test
    void discordUrlsAreRecognised() {
        assertTrue(ReportUpload.discord("https://discord.com/api/webhooks/1/abc"));
        assertTrue(ReportUpload.discord("https://canary.discord.com/api/webhooks/1/abc"));
        assertTrue(ReportUpload.discord("https://discordapp.com/api/webhooks/1/abc"));
        assertFalse(ReportUpload.discord("https://discord.com.evil.example/api/webhooks/1/abc"));
        assertFalse(ReportUpload.discord("https://example.com/upload"));
        assertFalse(ReportUpload.discord("not a url"));
        assertEquals("a\\\"b\\\\c\\n\\u0001", ReportUpload.json("a\"b\\c\n\u0001"));
    }

    @Test
    void retentionKeepsTheNewest(@TempDir File dir) throws Exception {
        for (int i = 1; i <= 5; i++) {
            Files.write(new File(dir, String.format("%04d_tester-0000000%d-x%s", i, i, ReportService.SUFFIX))
                    .toPath(), new byte[]{1});
        }
        Files.write(new File(dir, "notes.txt").toPath(), new byte[]{1});
        assertEquals(5, ReportService.highestNumber(dir));
        ReportService.prune(dir, 2);
        String[] left = dir.list();
        java.util.Arrays.sort(left);
        assertArrayEquals(new String[]{"0004_tester-00000004-x" + ReportService.SUFFIX,
                "0005_tester-00000005-x" + ReportService.SUFFIX, "notes.txt"}, left);
    }

    @Test
    void rawEndpointGetsTheGzipBody() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<byte[]> body = new AtomicReference<>();
        AtomicReference<String> type = new AtomicReference<>();
        AtomicReference<String> name = new AtomicReference<>();
        server.createContext("/upload", ex -> {
            body.set(readAll(ex.getRequestBody()));
            type.set(ex.getRequestHeaders().getFirst("Content-Type"));
            name.set(ex.getRequestHeaders().getFirst("X-Cryon-Report"));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.start();
        try {
            byte[] gzip = {31, -117, 8, 0, 1, 2, 3};
            int code = ReportUpload.send("http://127.0.0.1:" + server.getAddress().getPort() + "/upload", "m",
                    "0001_tester-x.actrace.gz", gzip);
            assertEquals(204, code);
            assertArrayEquals(gzip, body.get());
            assertEquals("application/gzip", type.get());
            assertEquals("0001_tester-x.actrace.gz", name.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void discordBodyCarriesMessageAndFile() {
        byte[] file = {1, 2, 3, 4};
        String body = new String(ReportUpload.discordBody("Report \"#1\"", "r.actrace.gz", file),
                StandardCharsets.ISO_8859_1);
        assertTrue(body.contains("name=\"payload_json\""), body);
        assertTrue(body.contains("{\"content\":\"Report \\\"#1\\\"\",\"allowed_mentions\":{\"parse\":[]}}"), body);
        assertTrue(body.contains("name=\"files[0]\"; filename=\"r.actrace.gz\""), body);
        assertTrue(body.contains("\u0001\u0002\u0003\u0004\r\n--"), "file bytes in the part");
        assertTrue(body.trim().endsWith("--"), "closing boundary");
    }

    @Test
    void failuresNeverNameTheUrl() {
        try {
            ReportUpload.send("http://127.0.0.1:1/secret-token-path", "m", "f", new byte[]{1});
        } catch (java.io.IOException e) {
            assertFalse(String.valueOf(e.getMessage()).contains("secret-token-path"), e.getMessage());
            return;
        }
        throw new AssertionError("port 1 accepted a connection");
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) {
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }
}
