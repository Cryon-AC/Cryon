package com.rajozost.anticheat.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;

/** What docs/RECORDER.md promises a server owner about the jar and the code. */
class RecorderJarTest {

    @Test
    void theJarHasNoCheckNoEngineAndNothingThatReachesTheInternet() throws IOException {
        List<String> found = new ArrayList<>();
        try (JarFile jar = new JarFile(System.getProperty("recorder.jar"))) {
            for (ZipEntry e : jar.stream().filter(j -> j.getName().endsWith(".class")).collect(Collectors.toList())) {
                assertTrue(e.getName().startsWith("com/rajozost/anticheat/recorder/"), e.getName());
                String code = new String(bytes(jar, e), StandardCharsets.ISO_8859_1);
                if (e.getName().endsWith("Checks.class") || e.getName().endsWith("/PlayerContext.class")
                        || code.contains("java/net/") || code.contains("java/nio/channels/")
                        || code.contains("java/lang/ProcessBuilder") || code.contains("java/lang/Runtime\u0001")) {
                    found.add(e.getName());
                }
            }
        }
        assertEquals(new ArrayList<String>(), found);
    }

    /** No way to act on a player, and none to write, change or hold back a packet: Taps passes each on as it came. */
    @Test
    void theCodeActsOnNobody() throws IOException {
        String[] never = {"kickPlayer", "setBanned", ".teleport(", ".damage(", "setHealth", "setVelocity", "setCancelled",
            "dispatchCommand", "broadcast", "writeAndFlush", ".setByte(", ".setInt(", ".writeByte(", "discardReadBytes"};
        String all = "";
        try (Stream<Path> files = Files.walk(Paths.get("src/main/java"))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).collect(Collectors.toList())) {
                all += new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
        }
        for (String call : never) {
            assertFalse(all.contains(call), call);
        }
        assertEquals(2, all.split("ctx\\.", -1).length - 1, "one line passes on what came in, one what goes out");
        assertTrue(all.contains("ctx.fireChannelRead(msg);") && all.contains("ctx.write(msg, promise);"));
    }

    private static byte[] bytes(JarFile jar, ZipEntry e) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (InputStream in = jar.getInputStream(e)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }
}
