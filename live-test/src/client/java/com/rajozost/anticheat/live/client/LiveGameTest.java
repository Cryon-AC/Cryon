package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.live.FlagWindow;
import com.rajozost.anticheat.live.ModernServer;
import com.rajozost.anticheat.live.TestServer;
import com.rajozost.anticheat.live.Violations;
import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mojang's own game, unchanged and with its window, plays on a real Paper server with Cryon ({@link GamePlayer} at the
 * keyboard and the mouse): two of them against each other, one over a bad line. Nothing it does is a cheat, so whatever
 * is flagged is flagged wrongly. Needs {@code xvfb-run} and Mesa: docs/LIVE-TEST.md, "The real game".
 */
class LiveGameTest {

    private static final double MINUTES = Double.parseDouble(System.getProperty("game.minutes", "5"));
    static final long SEED = Long.getLong("game.seed", 1L);
    /** What they walk on, another one every night: grass (none of ours), ice or soul sand. */
    private static final String FLOOR = System.getProperty("game.floor",
            new String[] {"soul_sand", "", "ice"}[(int) (SEED % 3L)]);
    private static final Pattern TICKS = Pattern.compile("client tick (\\d+),");
    private static final Pattern HITS = Pattern.compile("hits judged (\\d+)");
    private static final Pattern RIDDEN = Pattern.compile("judged against blocks: .*VehicleA (\\d+)");
    private static final Pattern JUDGED = Pattern.compile("judged against blocks: .*PredictionA (\\d+)");
    private static final Pattern SEATED = Pattern.compile("\\((\\d+) ticks in a seat\\)");
    /** Of a client's ticks on foot PredictionA judges at least so many: the rest are pushes by mobs and players. */
    private static final double LEAST_JUDGED = 0.4D;
    /** The game of the second has a text of a forbidden mod, as if it had the mod: ClientJ must say so, and only that. */
    private static final String MODDED = "GameFar";
    private static final Pattern MODS = Pattern.compile("forbidden mods: ([^,;]+)");
    private static final double LEAST_HITS = 5.0D * MINUTES;
    /** After the first of them came, the ground around it loads for a while. */
    private static final long CHUNKS_MS = 4000L;

    /** How often who plays with what is new gets another effect. */
    private static final long EFFECT_MS = 12_000L;

    /** Who plays, and over which line (null: none in between). */
    private static final Map<String, LagProxy.Profile> SEATS = new LinkedHashMap<>();

    static {
        SEATS.put("GameNear", null);
        SEATS.put("GameFar", new LagProxy.Profile("far", 60, 20, 0.5D));
    }

    private final Path dir = Paths.get(System.getProperty("live.dir"));
    private final List<Process> games = new ArrayList<>();
    private final List<LagProxy> lines = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();

    @Test
    void theRealGameIsNeverFlagged() throws Exception {
        boolean old = "1.8.8".equals(System.getProperty("live.server"));
        ClientRelease release = ClientRelease.of(System.getProperty("live.client", "1.21.11"));
        Path files = Paths.get(System.getProperty("oracle.jars")).resolve("client-" + release.id());
        release.download(files);
        StringBuilder report = new StringBuilder("## Det rigtige spil, " + release.id() + " ("
                + (old ? "PaperSpigot 1.8.8, ViaVersion" : ModernServer.chosen()) + ")\n\n");
        try (TestServer server = old ? old() : ModernServer.chosen().in("server-game")) {
            server.start(null);
            for (Map.Entry<String, LagProxy.Profile> seat : SEATS.entrySet()) {
                join(server, release, files, seat.getKey(), seat.getValue(), old);
                if (games.size() == 1) {
                    Thread.sleep(CHUNKS_MS);
                    GameArena.build(server, FLOOR, !old);
                }
            }
            play(server, old);
            for (String name : SEATS.keySet()) {
                played(server, name, report);
                asked(server, name, old, report);
            }
            leave();
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            // ClientE only says that it came through ViaVersion.
            v.entries.stream().filter(e -> !e.check.equals("ClientE") && (old || !e.line.contains(MODDED)
                    || !e.check.equals("ClientJ") && !e.check.equals("ClientI"))).forEach(e -> problems.add(e.line));
            if (!old && v.of(MODDED).stream().filter(e -> e.check.equals("ClientJ")).count() != 1L) {
                problems.add(MODDED + " should be flagged by ClientJ once: " + v.byCheck(MODDED));
            }
            FlagWindow.print(server.dataFolder().resolve("traces"), v, "");
        } finally {
            leave();
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Files.write(dir.resolve("live-game-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        assertTrue(problems.isEmpty(), () -> problems.size() + " problem(s):\n" + String.join("\n", problems));
    }

    /** Chance decides how much of its time a player fights: a game with few hits goes on, up to twice as long. */
    private void play(TestServer server, boolean old) throws IOException, InterruptedException {
        Random random = new Random(SEED);
        long length = (long) (MINUTES * 60_000.0D);
        long end = System.currentTimeMillis() + length;
        while (System.currentTimeMillis() < end || System.currentTimeMillis() < end + length && !fought(server)) {
            Thread.sleep(EFFECT_MS / SEATS.size());
            if (!old) {
                GameArena.ghastsBack(server);
            }
            for (String name : SEATS.keySet()) {
                if (!old && kit(name).equals("new") && random.nextInt(SEATS.size()) == 0) {
                    GameArena.effect(server, name, random);
                }
            }
        }
    }

    /** One of the two plays with what the new games brought, the other one the next night. */
    private static String kit(String name) {
        int seat = new ArrayList<>(SEATS.keySet()).indexOf(name);
        String chosen = System.getProperty("player.kit." + name, System.getProperty("player.kit"));
        return chosen != null ? chosen : (SEED + seat) % 2L == 0L ? "new" : "old";
    }

    /** Where most of these clients play: through ViaVersion on a 1.8.8 server. */
    private TestServer old() throws IOException, InterruptedException {
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava"));
        TestServer server = new TestServer(dir.resolve("server-game"), cache, java,
                Paths.get(System.getProperty("live.plugin"))).via(cache).dialect(GameArena::as18);
        server.mobs();
        return server;
    }

    private void join(TestServer server, ClientRelease release, Path files, String name, LagProxy.Profile line,
            boolean old) throws IOException, InterruptedException {
        int port = server.joinPort();
        if (line != null) {
            LagProxy between = new LagProxy(port, line, SEED);
            lines.add(between);
            port = between.port;
        }
        Path own = dir.resolve("game-" + name);
        Files.createDirectories(own);
        Files.write(own.resolve("options.txt"), (GameArena.OPTIONS + (name.equals(MODDED) ? modded(own) : ""))
                .getBytes(StandardCharsets.UTF_8));
        List<String> command = new ArrayList<>(List.of("xvfb-run", "-a", "-s", "-screen 0 480x320x24",
                System.getProperty("oracle.java" + release.java), "-Xmx1200m", "-XX:+UseSerialGC",
                // As for the client oracle: the loader renames the game's classes, the verifier would load all of them.
                "-XX:+UnlockDiagnosticVMOptions", "-XX:-BytecodeVerificationRemote", "-Dplayer.ground=" + (old ? GameArena.GROUND_18 : GamePlayer.FLAT),
                "-Dplayer.kit=" + (old ? "old" : kit(name))));
        if (release.java >= 25) {
            command.addAll(List.of("--enable-native-access=ALL-UNNAMED",
                    "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED"));
        }
        for (String key : new String[] {"player.only", "player.slot"}) {
            String value = System.getProperty(key + "." + name, System.getProperty(key));
            if (value != null) {
                command.add("-D" + key + "=" + value);
            }
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), GameClient.class.getName(), release.id(),
                files.toAbsolutePath().toString(), System.getProperty("game.window"), name, "127.0.0.1:" + port,
                Long.toString(SEED + games.size()), own.toAbsolutePath().toString()));
        ProcessBuilder game = new ProcessBuilder(command).directory(own.toFile()).redirectErrorStream(true)
                .redirectOutput(own.resolve("output.txt").toFile());
        // Mesa's software renderer: a slow computer's frames, but the same on every machine. No thread of its own (0):
        // Mesa 25.2 frees a frame's fence while that thread still signals it, and the game hangs or dies.
        game.environment().putAll(Map.of("LIBGL_ALWAYS_SOFTWARE", "1", "GALLIUM_DRIVER", "llvmpipe",
                "LP_NUM_THREADS", "0",
                // 26.x: Xvfb has no GLX visual with an sRGB framebuffer, EGL has.
                "SDL_VIDEO_FORCE_EGL", "1"));
        int from = server.lines();
        games.add(game.start());
        server.waitFor(Pattern.compile(name + "\\[/.*logged in"), 180, from);
        // plugins/Cryon/traces: what it sent and was told, to look a flag up in.
        server.command("cryon trace " + name);
        GameArena.equip(server, name, !old && kit(name).equals("new"));
    }

    /** Puts the text of a forbidden mod in a resource pack, where the game looks for a mod's too; the options for it. */
    private static String modded(Path own) throws IOException {
        Path pack = own.resolve("resourcepacks/mods");
        Path language = pack.resolve("assets/meteor-client/lang/en_us.json");
        Files.createDirectories(language.getParent());
        Files.write(language, "{\"key.meteor-client.open-gui\": \"Open GUI\"}".getBytes(StandardCharsets.UTF_8));
        Files.write(pack.resolve("pack.mcmeta"), ("{\"pack\":{\"description\":\"\",\"pack_format\":15,"
                + "\"supported_formats\":[1,9999],\"min_format\":1,\"max_format\":9999}}").getBytes(StandardCharsets.UTF_8));
        return "resourcePacks:[\"vanilla\",\"file/mods\"]\n";
    }

    /** ClientJ asked it, it answered, and no frame showed the window that takes. */
    private void asked(TestServer server, String name, boolean old, StringBuilder report)
            throws IOException, InterruptedException {
        if (Files.readString(dir.resolve("game-" + name).resolve("output.txt")).contains(GamePlayer.SAW_ANVIL)) {
            problems.add(name + " saw the window of ClientJ's question");
        }
        String said = said(server, name);
        Matcher m = MODS.matcher(said == null ? "" : said);
        String mods = m.find() ? m.group(1) : "not asked";
        report.append("- ").append(name).append(": forbidden mods: ").append(mods).append('\n');
        if (!old && !mods.equals(name.equals(MODDED) ? "Meteor Client" : "none")) {
            problems.add(name + ": forbidden mods: " + mods);
        }
    }

    /** Whether both hit often enough; one that left hits no more. */
    private boolean fought(TestServer server) throws IOException, InterruptedException {
        for (String name : SEATS.keySet()) {
            String said = said(server, name);
            if (said != null && number(HITS, said) < LEAST_HITS) {
                return false;
            }
        }
        return true;
    }

    /** What the server knows of a player; null if it left. */
    private static String said(TestServer server, String name) throws InterruptedException, IOException {
        int from = server.lines();
        server.command("cryon info " + name + " verbose");
        try {
            server.waitFor(JUDGED, 10, from);
        } catch (IOException e) {
            return null;
        }
        return String.join("\n", server.output(from));
    }

    /** What the server says of a player that has played: enough of it was judged for its silence to mean something. */
    private void played(TestServer server, String name, StringBuilder report) throws IOException, InterruptedException {
        String said = said(server, name);
        if (said == null) {
            problems.add(server.lost(name, "no longer on the server"));
            return;
        }
        long ticks = number(TICKS, said);
        long judged = number(JUDGED, said);
        long hits = number(HITS, said);
        long seated = Math.max(0L, number(SEATED, said)); // a 1.8 server does not say
        report.append(String.format("- %s (%s): %d ticks, %d judged by PredictionA, %d in a seat, %d judged by VehicleA, "
                + "%d hits%n", name, SEATS.get(name) == null ? "local" : SEATS.get(name), ticks, judged, seated,
                Math.max(0L, number(RIDDEN, said)), hits));
        if (ticks < MINUTES * 60 * 20 * 0.7D || judged < LEAST_JUDGED * (ticks - seated) || hits < LEAST_HITS) {
            problems.add(name + " hardly played: " + ticks + " ticks, " + seated + " in a seat, " + judged + " judged, "
                    + hits + " hits");
        }
    }

    private static long number(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? Long.parseLong(m.group(1)) : -1L;
    }

    /** {@code xvfb-run} leaves the game behind when it is stopped itself. */
    private void leave() throws IOException {
        for (Process game : games) {
            game.descendants().forEach(ProcessHandle::destroy);
            game.destroy();
        }
        games.clear();
        for (LagProxy line : lines) {
            line.close();
        }
        lines.clear();
    }
}
