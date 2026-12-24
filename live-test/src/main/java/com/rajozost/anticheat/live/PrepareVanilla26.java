package com.rajozost.anticheat.live;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Downloads what the vehicle oracle of 26.4.1 runs against: Mojang's vanilla client, which has its own names since 26.1,
 * and the libraries its common code needs, unpacked from the server. Nothing of it is committed; each file is checked
 * against its SHA-256.
 *
 * <p>Usage: {@code PrepareVanilla26 <cache dir>}; writes {@code <cache dir>/oracle/client-26.4.1.jar} and
 * {@code <cache dir>/oracle/lib-26.4.1/}.
 */
public final class PrepareVanilla26 {

    private static final String OBJECTS = "https://launcher.mojang.com/v1/objects/";
    public static final String CLIENT_URL = OBJECTS + "c51ee711a01fe08367403248f57ab6be85b372ac/client.jar";
    public static final String CLIENT_SHA256 = "32a48281531d930e37901a7dda4bfa945f4ad92cbd3bd00308bfcc63a52809a1";
    public static final String SERVER_URL = OBJECTS + "20079a472e74225dc17f924ae69eb7710b372f58/server.jar";
    public static final String SERVER_SHA256 = "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96";
    public static final String CLIENT = "client-26.4.1.jar";
    public static final String LIBRARIES = "lib-26.4.1";

    private PrepareVanilla26() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]).resolve("oracle");
        Files.createDirectories(dir);
        Path server = TestServer.download(SERVER_URL, SERVER_SHA256, dir.resolve("server-26.4.1.jar"));
        PrepareVanilla20.libraries(server, dir.resolve(LIBRARIES));
        // Last: the build takes this file as the sign that all is there.
        TestServer.download(CLIENT_URL, CLIENT_SHA256, dir.resolve(CLIENT));
    }
}
