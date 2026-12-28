package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.live.TestServer;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Servers of modern releases with Mojang's own names, and their libraries. From 26.1 Mojang's jar has them; for older
 * ones it is Paper's, which its launcher makes from Mojang's (needs a Java 21: {@code -Doracle.modernJava=<java>}).
 */
final class ModernJars {

    private static final String PAPER = "https://fill-data.papermc.io/v1/objects/";
    private static final String[] PAPER_JARS = {
            "4b011f5adb5f6c72007686a223174fce82f31aeb4b34faf4652abc840b47e640/paper-1.20.6-151.jar",
            "39bd8c00b9e18de91dcabd3cc3dcfa5328685a53b7187a2f63280c22e2d287b9/paper-1.21.1-133.jar",
            "5ee4f542f628a14c644410b08c94ea42e772ef4d29fe92973636b6813d4eaffc/paper-1.21.4-232.jar",
            "2b1e11c038d4ea44d7932c3bbd00c41b120f7e5b7824dd008fdc4dd18e5e8db1/paper-1.21.11-133.jar"};
    /** Mojang's 26.4.1. */
    private static final String MOJANG = "26.4.1";
    private static final String MOJANG_URL =
            "https://piston-data.mojang.com/v1/objects/20079a472e74225dc17f924ae69eb7710b372f58/server.jar";
    private static final String MOJANG_SHA256 = "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96";

    private ModernJars() {
    }

    static URL[] of(String release) throws IOException {
        Path cache = Files.createDirectories(Paths.get(System.getProperty("oracle.jars")));
        Path dir = Files.createDirectories(cache.resolve("modern-" + release));
        if (release.equals(MOJANG)) {
            unpack(TestServer.download(MOJANG_URL, MOJANG_SHA256, cache.resolve("server-" + release + ".jar")), dir);
        } else {
            patch(paper(release), dir);
        }
        List<URL> urls = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".jar")
                    && (f.startsWith(dir.resolve("versions")) || f.startsWith(dir.resolve("libraries"))))
                    .sorted().collect(Collectors.toList())) {
                urls.add(p.toUri().toURL());
            }
        }
        return urls.toArray(new URL[0]);
    }

    private static String paper(String release) {
        for (String jar : PAPER_JARS) {
            if (jar.contains("/paper-" + release + "-")) {
                return jar;
            }
        }
        throw new IllegalArgumentException(release);
    }

    static boolean has(URL[] jars, String type) throws IOException {
        try (URLClassLoader loader = new URLClassLoader(jars, null)) {
            return loader.getResource(type + ".class") != null;
        }
    }

    /** The server and its libraries lie inside Mojang's jar. */
    private static void unpack(Path jar, Path dir) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry e : zip.stream().filter(z -> z.getName().endsWith(".jar")).collect(Collectors.toList())) {
                Path target = dir.resolve(e.getName().substring("META-INF/".length())).normalize();
                if (target.startsWith(dir) && !Files.exists(target)) {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = zip.getInputStream(e)) {
                        Files.copy(in, target);
                    }
                }
            }
        }
    }

    private static void patch(String object, Path dir) throws IOException {
        Path done = dir.resolve("patched");
        if (Files.exists(done)) {
            return;
        }
        String java = System.getProperty("oracle.modernJava");
        Assumptions.assumeTrue(java != null, "no -Doracle.modernJava");
        int slash = object.indexOf('/');
        Path jar = TestServer.download(PAPER + object, object.substring(0, slash), dir.resolve(object.substring(slash + 1)));
        Process p = new ProcessBuilder(java, "-Dpaperclip.patchonly=true", "-jar", jar.toAbsolutePath().toString())
                .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(dir.resolve("patch.log").toFile()).start();
        try {
            if (p.waitFor() != 0) {
                throw new IOException("Paper's launcher failed, see " + dir.resolve("patch.log"));
            }
        } catch (InterruptedException e) {
            p.destroyForcibly();
            throw new IOException(e);
        }
        Files.delete(jar);
        try (Stream<Path> files = Files.list(dir.resolve("cache"))) {
            for (Path mojang : files.collect(Collectors.toList())) {
                Files.delete(mojang);
            }
        }
        Files.createFile(done);
    }
}
