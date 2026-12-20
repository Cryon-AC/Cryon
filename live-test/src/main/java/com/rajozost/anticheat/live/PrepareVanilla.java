package com.rajozost.anticheat.live;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;

/**
 * Builds the jar the physics oracle runs against: Mojang's vanilla 1.8.8 server (not Paper: Paper's
 * {@code Entity.move} checks block collisions before the move and skips zero moves, vanilla after), with Spigot's
 * names from BuildData (the same names as Paper's {@code net.minecraft.server.v1_8_R3}, in {@code net.minecraft.server}).
 * Nothing of it is committed: the jar is downloaded and checked against its SHA-256, the mappings come from the
 * BuildData commit Spigot 1.8.8 was built from, and SpecialSource (on the classpath) renames.
 *
 * <p>Usage: {@code PrepareVanilla <cache dir>}; writes {@code <cache dir>/oracle/vanilla-1.8.8-mapped.jar}.
 */
public final class PrepareVanilla {

    public static final String SERVER_URL =
            "https://launcher.mojang.com/v1/objects/5fafba3f58c40dc51b5c3ca72a98f62dfdae1db7/server.jar";
    public static final String SERVER_SHA256 = "39aef720dc5309476f56f2e96a516f3dd3041bbbf442cbfd47d63acbd06af31e";
    public static final String BUILDDATA_URL = "https://hub.spigotmc.org/stash/scm/spigot/builddata.git";
    /** BuildData of Spigot 1.8.8 (hub.spigotmc.org/versions/1.8.8.json). */
    public static final String BUILDDATA_COMMIT = "838b40587fa7a68a130b75252959bc8a3481d94f";
    public static final String MAPPED = "vanilla-1.8.8-mapped.jar";

    private PrepareVanilla() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]).resolve("oracle");
        Path mapped = dir.resolve(MAPPED);
        if (Files.exists(mapped)) {
            return;
        }
        Files.createDirectories(dir);
        Path server = TestServer.download(SERVER_URL, SERVER_SHA256, dir.resolve("server-1.8.8.jar"));
        Path data = dir.resolve("builddata");
        Path mappings = data.resolve("mappings");
        if (!Files.exists(mappings.resolve("bukkit-1.8.8-members.csrg"))) {
            delete(data);
            git(dir, "clone", "--quiet", "--filter=blob:none", "--no-checkout", BUILDDATA_URL, data.toString());
            git(data, "checkout", "--quiet", BUILDDATA_COMMIT);
        }
        Path classes = dir.resolve("step-classes.jar");
        Path members = dir.resolve("step-members.jar");
        Path pkg = dir.resolve("package.srg");
        // BuildData's own package.srg ("./ net/minecraft/server/") is not applied by SpecialSource's map command.
        Files.write(pkg, "PK: . net/minecraft/server\n".getBytes(StandardCharsets.UTF_8));
        Method ss = Class.forName("net.md_5.specialsource.SpecialSource").getMethod("main", String[].class);
        ss.invoke(null, (Object) new String[]{"map", "-q", "-i", server.toString(),
                "-m", mappings.resolve("bukkit-1.8.8-cl.csrg").toString(), "-o", classes.toString()});
        ss.invoke(null, (Object) new String[]{"map", "-q", "-i", classes.toString(),
                "-m", mappings.resolve("bukkit-1.8.8-members.csrg").toString(), "-o", members.toString(),
                "--access-transformer", mappings.resolve("bukkit-1.8.8.at").toString()});
        Path tmp = dir.resolve(MAPPED + ".part");
        ss.invoke(null, (Object) new String[]{"map", "-q", "-i", members.toString(), "-m", pkg.toString(),
                "-o", tmp.toString()});
        Files.move(tmp, mapped, StandardCopyOption.REPLACE_EXISTING);
        Files.delete(classes);
        Files.delete(members);
    }

    private static void git(Path dir, String... args) throws IOException, InterruptedException {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).inheritIO().start();
        if (!p.waitFor(5, TimeUnit.MINUTES) || p.exitValue() != 0) {
            throw new IOException("git " + String.join(" ", args) + " failed");
        }
    }

    private static void delete(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (java.util.stream.Stream<Path> s = Files.walk(p)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        }
    }
}
