package com.rajozost.anticheat.spigot;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UploadServiceTest {

    @TempDir
    File data;
    private HttpServer server;
    private final List<String[]> requests = new ArrayList<>();
    private final AtomicInteger status = new AtomicInteger(201);
    private final java.util.concurrent.atomic.AtomicReference<String> reply =
            new java.util.concurrent.atomic.AtomicReference<>("{\"message\":\"Bad credentials\"}");

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream in = exchange.getRequestBody()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    body.write(buf, 0, n);
                }
            }
            synchronized (requests) {
                requests.add(new String[]{exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(body.toByteArray(), StandardCharsets.UTF_8)});
            }
            byte[] answer = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), answer.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private UploadService service(File traces) {
        return new UploadService(null, Logger.getLogger("test"), data,
                "http://127.0.0.1:" + server.getAddress().getPort(), new TraceCommand(null, null, traces), null,
                new File(data, "recordings"), null);
    }

    private static UploadService.Settings settings() {
        return new UploadService.Settings(true, "owner/data", "secret-token", "", "Main Server", true, true, true,
                true, true, 40L, 5L);
    }

    @Test
    void uploadsAFinishedTraceOnceGzipped() throws Exception {
        File traces = new File(data, "traces");
        assertTrue(traces.mkdirs());
        byte[] content = new byte[300_001];
        new Random(4).nextBytes(content);
        File trace = new File(traces, "001_Alice-20261216-120000.actrace");
        Files.write(trace.toPath(), content);
        assertTrue(trace.setLastModified(System.currentTimeMillis() - 120_000L));
        File fresh = new File(traces, "002_Bob-20261216-120100.actrace");
        Files.write(fresh.toPath(), new byte[]{1, 2, 3});

        UploadService u = service(traces);
        UploadService.Settings s = settings();
        u.configure(s);
        u.scan(s);
        assertEquals(1, requests.size(), "the trace still being written is left alone");
        String[] r = requests.get(0);
        assertEquals("PUT", r[0]);
        assertEquals("/repos/owner/data/contents/Main-Server/traces/001_Alice-20261216-120000.actrace.gz", r[1]);
        assertEquals("Bearer secret-token", r[2]);
        assertTrue(r[3].startsWith("{\"message\":\"upload Main-Server/traces/"), r[3]);
        String b64 = r[3].substring(r[3].indexOf("\"content\":\"") + 11, r[3].length() - 2);
        ByteArrayOutputStream unzipped = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(b64)))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                unzipped.write(buf, 0, n);
            }
        }
        assertArrayEquals(content, unzipped.toByteArray());

        u.scan(s);
        assertEquals(1, requests.size(), "uploaded once");
        // A restart reads the index.
        service(traces).scan(s);
        assertEquals(1, requests.size());
        assertTrue(new String(Files.readAllBytes(new File(data, UploadService.INDEX).toPath()),
                StandardCharsets.UTF_8).contains("traces/001_Alice-20261216-120000.actrace"));
    }

    @Test
    void aRejectedTokenStopsUploads() throws Exception {
        File traces = new File(data, "traces");
        assertTrue(traces.mkdirs());
        for (int i = 1; i <= 2; i++) {
            File f = new File(traces, "00" + i + "_A-x.actrace");
            Files.write(f.toPath(), new byte[]{(byte) i});
            assertTrue(f.setLastModified(System.currentTimeMillis() - 120_000L));
        }
        status.set(401);
        UploadService u = service(traces);
        UploadService.Settings s = settings();
        u.configure(s);
        u.scan(s);
        assertEquals(1, requests.size(), "stops at the first refusal");
        assertTrue(u.status().startsWith("stopped: HTTP 401"), u.status());
        assertTrue(!u.status().contains("secret-token"));
    }

    @Test
    void anExistingPathCountsAsUploadedOtherValidationErrorsDoNot() throws Exception {
        File traces = new File(data, "traces");
        assertTrue(traces.mkdirs());
        File f = new File(traces, "001_A-x.actrace");
        Files.write(f.toPath(), new byte[]{1});
        assertTrue(f.setLastModified(System.currentTimeMillis() - 120_000L));
        UploadService u = service(traces);
        UploadService.Settings s = settings();
        u.configure(s);
        status.set(422);
        reply.set("{\"message\":\"No commit found for the ref nope\"}");
        u.scan(s);
        u.scan(s);
        assertEquals(2, requests.size(), "a refused request is tried again");
        reply.set("{\"message\":\"Invalid request.\\n\\n\\\"sha\\\" wasn't supplied.\"}");
        u.scan(s);
        u.scan(s);
        assertEquals(3, requests.size(), "the file is there already: remembered");
    }

    @Test
    void namesAndJson() {
        assertEquals("server", UploadService.folderName("  "));
        assertEquals("Lobby-1", UploadService.folderName("Lobby/1"));
        assertEquals("a%20b/c.actrace.gz", UploadService.encodePath("a b/c.actrace.gz"));
        assertEquals("\"a\\\"b\\\\c\\u000a\"", UploadService.json("a\"b\\c\n"));
        assertTrue(!settings().key().contains("secret"));
    }
}
