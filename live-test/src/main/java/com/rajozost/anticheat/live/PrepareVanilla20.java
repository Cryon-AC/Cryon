package com.rajozost.anticheat.live;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Builds the jar the vehicle oracle runs against: Mojang's vanilla 1.20.1 client, renamed with Mojang's own mappings,
 * and the libraries its common code needs, unpacked from the 1.20.1 server. Nothing of it is committed: every file is
 * downloaded and checked against its SHA-256, and SpecialSource (on the classpath) renames.
 *
 * <p>Usage: {@code PrepareVanilla20 <cache dir>}; writes {@code <cache dir>/oracle/vanilla-1.20.1-mapped.jar} and
 * {@code <cache dir>/oracle/lib-1.20.1/}.
 */
public final class PrepareVanilla20 {

    private static final String OBJECTS = "https://launcher.mojang.com/v1/objects/";
    public static final String CLIENT_URL = OBJECTS + "0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838/client.jar";
    public static final String CLIENT_SHA256 = "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f";
    public static final String MAPPINGS_URL = OBJECTS + "6c48521eed01fe2e8ecdadbd5ae348415f3c47da/client.txt";
    public static final String MAPPINGS_SHA256 = "67bfc33ef0c7103f002d6ac134f8eddd3d67e2ce45d266e83816d1a2e2c9b01d";
    public static final String SERVER_URL = OBJECTS + "84194a2f286ef7c14ed7ce0090dba59902951553/server.jar";
    public static final String SERVER_SHA256 = "3af73a9dc5a102e38147946360dd27d4d70bae7055bf91cf2151cd5d121b79e0";
    public static final String MAPPED = "vanilla-1.20.1-mapped.jar";
    public static final String LIBRARIES = "lib-1.20.1";

    private PrepareVanilla20() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]).resolve("oracle");
        Path mapped = dir.resolve(MAPPED);
        if (Files.exists(mapped)) {
            return;
        }
        Files.createDirectories(dir);
        Path client = TestServer.download(CLIENT_URL, CLIENT_SHA256, dir.resolve("client-1.20.1.jar"));
        Path names = TestServer.download(MAPPINGS_URL, MAPPINGS_SHA256, dir.resolve("client-1.20.1.txt"));
        Path server = TestServer.download(SERVER_URL, SERVER_SHA256, dir.resolve("server-1.20.1.jar"));
        libraries(server, dir.resolve(LIBRARIES));
        Path tmp = dir.resolve(MAPPED + ".part");
        Method ss = Class.forName("net.md_5.specialsource.SpecialSource").getMethod("main", String[].class);
        ss.invoke(null, (Object) new String[]{"map", "-q", "-i", client.toString(), "-m", names.toString(),
                "-o", tmp.toString()});
        Files.move(tmp, mapped, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void libraries(Path server, Path out) throws Exception {
        Files.createDirectories(out);
        try (ZipFile zip = new ZipFile(server.toFile())) {
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                String name = entry.getName();
                if (name.startsWith("META-INF/libraries/") && name.endsWith(".jar")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, out.resolve(name.substring(name.lastIndexOf('/') + 1)),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }
}
