package com.rajozost.anticheat.live.client;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Mojang's whole game, with its window, its connection and its screens, played by {@link GamePlayer} through the
 * keyboard and the mouse. In a JVM of its own.
 */
public final class GameClient {

    private GameClient() {
    }

    /** {@code <release> <its files> <what its window needs> <name> <host:port> <seed> <directory to play in>}. */
    public static void main(String[] args) throws Exception {
        ClientRelease release = ClientRelease.of(args[0]);
        Path files = Paths.get(args[1]);
        List<Path> jars = new ArrayList<>(ClientRelease.jars(files));
        for (String jar : args[2].split(File.pathSeparator)) {
            jars.add(Paths.get(jar));
        }
        Path names = release.names(files);
        ClientLoader loader = new ClientLoader(jars, names == null ? null : new MojangNames(names, files.resolve("client.jar")),
                Set.of(), Set.of(), Set.of());
        Thread.currentThread().setContextClassLoader(loader);
        GamePlayer player = new GamePlayer(new Reach(loader), loader, Long.parseLong(args[5]));
        Thread driver = new Thread(player, "player");
        driver.setDaemon(true);
        driver.start();
        String dir = args[6];
        Class.forName("net.minecraft.client.main.Main", true, loader).getMethod("main", String[].class).invoke(null,
                (Object) new String[] {"--username", args[3], "--version", args[0], "--gameDir", dir, "--assetsDir",
                    dir + "/assets", "--assetIndex", "none", "--accessToken", "0", "--versionType", "release", "--width", "320",
                    "--height", "240", "--quickPlayMultiplayer", args[4]});
    }
}
