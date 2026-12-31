package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The modern servers of the live tests, one release a run ({@code -Dlive.server=1.21.1}; without it 1.21.11, that of
 * the bots, which {@code -Dlive.client=1.21.3}, 1.21.1, 1.20.6 or 1.20.4 makes that). On another release ViaVersion and
 * ViaBackwards stand between the server and the bots, as they do for players of another release: on the server, or with
 * {@code -Dlive.velocity=true} on a Velocity in front of it.
 */
public enum ModernServer {
    /** Paper runs on Spigot's names up to here. */
    V1_20_1("1.20.1", 196, "234a9b32098100c6fc116664d64e36ccdb58b5b649af0f80bcccb08b0255eaea"),
    V1_20_4("1.20.4", 499, "cabed3ae77cf55deba7c7d8722bc9cfd5e991201c211665f9265616d9fe5c77b"),
    V1_20_6("1.20.6", 151, "4b011f5adb5f6c72007686a223174fce82f31aeb4b34faf4652abc840b47e640"),
    V1_21_1("1.21.1", 133, "39bd8c00b9e18de91dcabd3cc3dcfa5328685a53b7187a2f63280c22e2d287b9"),
    V1_21_3("1.21.3", 83, "87e973e1d338e869e7fdbc4b8fadc1579d7bb0246a0e0cf6e5700ace6c8bc17e"),
    V1_21_4("1.21.4", 232, "5ee4f542f628a14c644410b08c94ea42e772ef4d29fe92973636b6813d4eaffc"),
    V1_21_8("1.21.8", 60, "8de7c52c3b02403503d16fac58003f1efef7dd7a0256786843927fa92ee57f1e"),
    V1_21_11("1.21.11", 133, "2b1e11c038d4ea44d7932c3bbd00c41b120f7e5b7824dd008fdc4dd18e5e8db1"),
    /** From here on the server needs Java 25. */
    V26_2("26.2", 135, "ef3dbc68b013deafdbbee3bebf1ba351671ebcda94a8f136809b7532d5ba2fe1"),
    V26_3("26.3", 278, "4f241ca112ac83c862ef6ccb06fa9b6f89a2e65a3ca20d0d3e0ab90815683a80"),
    V26_4_1("26.4.1", 93, "ba670a4a7c901911a4c54a5ac234c20428db3ea5c50bacb11ca2c5d614f12d5f");

    /** The {@code config.yml} for bots that do not move as a client does: a setback would come with every other move. */
    public static final String NO_SETBACKS = "mitigation:\n  setback: false\n";

    private static final String URL = "https://fill-data.papermc.io/v1/objects/";
    /** The release of the bots, that of a server here, 1.19.4, 1.19.2, 1.18.2 or 1.17.1. */
    private static final int LOWEST = -64;
    /** Where a player stands on a flat world. */
    private static final int FLAT = LOWEST + 4;
    private static final int OLD_GROUND = 4;
    /** And on that of the bots: the world of a client before 1.17 begins at 0. */
    static final int GROUND = Connection.BOTS < Protocols.V1_17 ? 20 : FLAT;
    private static final String CLIENT = System.getProperty("live.client", V1_21_11.release);
    /** 1.8.8's scenarios run with their clients on the {@link #chosen} server. */
    static final boolean OLD_CLIENTS = Boolean.getBoolean("live.modern");
    private static final boolean VELOCITY = Boolean.getBoolean("live.velocity");
    private static final Pattern SETBACKS = Pattern.compile("setbacks (\\d+) \\(.*");
    private static final Pattern BREAK_SPEED = Pattern.compile("attribute (\\S+) minecraft:block_break_speed base set (\\S+)");
    private static final Pattern WRITTEN = Pattern.compile("LIVESTATES written");

    private final String release;
    private final int build;
    private final String sha256;

    ModernServer(String release, int build, String sha256) {
        this.release = release;
        this.build = build;
        this.sha256 = sha256;
    }

    /** The one this run is on. */
    public static ModernServer chosen() {
        return named(System.getProperty("live.server", V1_21_11.release));
    }

    /** The one of the bots' own release ({@code Connection.BOTS}), or the first after it. */
    private static ModernServer bots() {
        return CLIENT.startsWith("1.1") ? V1_20_1 : named(CLIENT);
    }

    private static ModernServer named(String wanted) {
        for (ModernServer s : values()) {
            if (s.release.equals(wanted)) {
                return s;
            }
        }
        throw new IllegalArgumentException("no server " + wanted);
    }

    public boolean ofTheBots() {
        return release.equals(CLIENT);
    }

    /** What the bots dig with: ViaBackwards shows a client before 1.21.9 an iron pickaxe for a copper one. */
    public String pickaxe() {
        return hasCopperTools() ? "copper_pickaxe" : "diamond_pickaxe";
    }

    /** How fast that is on stone, to the bots. */
    public float pickaxeSpeed() {
        return !hasCopperTools() ? 8.0F : bots().hasCopperTools() ? 5.0F : 6.0F;
    }

    /**
     * Paper before 1.20.2, with or without Cryon: of 12 logins at once about 1 in 50 never gets further than its Login
     * Success, because the server's switch of the connection to its play packets races with its network thread.
     */
    boolean losesLogins() {
        return compareTo(V1_20_1) <= 0;
    }

    /** Whether an answer to what kept the connection before the world came is one too many after that. */
    boolean forgetsKeepAlives() {
        return compareTo(V26_2) >= 0;
    }

    /** Reach, size, gravity and the like are attributes, and an item has components. */
    public boolean hasReachAttributes() {
        return compareTo(V1_20_6) >= 0;
    }

    /** The bots know their digging speed: it is Haste, or an attribute they have too. */
    public boolean tellsDigSpeed() {
        return !hasReachAttributes()
                || Protocols.hasAttribute(Connection.BOTS, ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED);
    }

    /** Swift Sneak and the like are attributes, and wind charges no experiment. */
    public boolean hasGearAttributes() {
        return compareTo(V1_21_1) >= 0;
    }

    /** An item carries its picture's name, by which a totem or crystal can look like another item's. */
    public boolean hasItemModels() {
        return compareTo(V1_21_3) >= 0 && bots().compareTo(V1_21_3) >= 0;
    }

    /** The name of a boat: from 1.21.2 on every wood has its own. */
    public String boat() {
        return compareTo(V1_21_3) >= 0 ? "minecraft:oak_boat" : "minecraft:boat";
    }

    /** The place of a scoreboard below players' names. */
    String belowName() {
        return "setdisplay " + (compareTo(V1_20_4) >= 0 ? "below_name" : "belowName");
    }

    /** The command that keeps an explosion from moving {@code player}. */
    public String unmovedByExplosions(String player) {
        return hasGearAttributes() ? "attribute " + player + " minecraft:explosion_knockback_resistance base set 1"
                : "item replace entity " + player + " armor.feet with diamond_boots[enchantments={\"minecraft:blast_protection\":10}]";
    }

    /** Whether the bots dig with them: behind a Velocity they keep to the tools that every release has. */
    private boolean hasCopperTools() {
        return compareTo(V1_21_11) >= 0 && !VELOCITY;
    }

    /** Whether an item can slow whoever uses it by another factor, for the server and the bots. */
    public boolean hasUseEffects() {
        return compareTo(V1_21_11) >= 0 && bots().compareTo(V1_21_11) >= 0;
    }

    @Override
    public String toString() {
        return "Paper " + release + (ofTheBots() ? "" : " med " + CLIENT + "-klienter gennem ViaVersion"
                + (VELOCITY ? " på Velocity" : ""));
    }

    /** What a report's name ends with. */
    public String suffix() {
        String clients = bots() == V1_21_11 ? "" : "-klient-" + CLIENT;
        return ofTheBots() ? clients : clients + "-" + release + (VELOCITY ? "-velocity" : "");
    }

    /** In {@code live.dir}'s folder {@code name}, with Cryon and the helper. */
    public TestServer in(String name) throws IOException {
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        TestServer server = plain(dir.resolve(name + suffix()), cache, java, Paths.get(System.getProperty("live.plugin")))
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=" + GROUND)
                .helper(Paths.get(System.getProperty("live.helper"))).dialect(this::command);
        if (ofTheBots()) {
            return server;
        }
        if (GROUND != FLAT) {
            server.layers(layers(GROUND));
        }
        if (bots() == V1_21_3 && compareTo(V26_3) >= 0) {
            server.nextVia(cache);
        } else {
            server.via(cache).backwards(cache);
        }
        return VELOCITY ? server.behindVelocity(cache) : server;
    }

    /**
     * The server of a scenario with 1.8 clients: Paper 1.8.8, or with {@link #OLD_CLIENTS} the {@link #chosen} one behind
     * ViaVersion, ViaBackwards and ViaRewind. That takes 1.8's commands ({@link OldCommands}) and has its ground at {@link
     * #OLD_GROUND}: such a client sees nothing below 0.
     */
    public static TestServer forOldClients(String name) throws IOException, InterruptedException {
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        String own = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        if (!OLD_CLIENTS) {
            return new TestServer(dir.resolve(name), cache, Paths.get(System.getProperty("live.java", own)), plugin);
        }
        ModernServer server = chosen();
        return server.plain(dir.resolve(name + "-" + server.release), cache,
                        Paths.get(System.getProperty("live.modernJava", own)), plugin)
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=" + OLD_GROUND)
                .helper(Paths.get(System.getProperty("live.helper"))).layers(layers(OLD_GROUND)).via(cache).rewind(cache)
                .visited().dialect(c -> server.command(OldCommands.modern(c, server)));
    }

    /** Lets {@code player} hit as hard as on 1.8.8, however soon after its last hit, on a server with 1.8 clients. */
    static void withoutCooldown(TestServer server, String player) throws IOException {
        if (OLD_CLIENTS) {
            server.command("attribute " + player + " minecraft:attack_speed base set 1000");
        }
    }

    private static String layers(int ground) {
        return "{\"layers\":[{\"block\":\"bedrock\",\"height\":1},{\"block\":\"dirt\",\"height\":" + (ground - LOWEST - 2)
                + "},{\"block\":\"grass_block\",\"height\":1}],\"biome\":\"plains\"}";
    }

    /** With the plugin alone, or without it if that is null. */
    public TestServer plain(Path dir, Path cache, Path java, Path plugin) throws IOException {
        // Paperclip keeps the vanilla server, its libraries and the patched jar in there.
        Path repo = cache.resolve("paper-" + release);
        Files.createDirectories(repo);
        String file = "paper-" + release + "-" + build + ".jar";
        Path jar = TestServer.download(URL + sha256 + "/" + file, sha256, cache.resolve(file));
        return TestServer.modern(dir, java, plugin, jar, repo);
    }

    /** The bots' block states on {@code server}, which runs; {@code name} is of this test's files. */
    public ModernStates states(TestServer server, String name) throws IOException, InterruptedException {
        Path file = Paths.get(System.getProperty("live.dir")).resolve(name + suffix() + ".tsv").toAbsolutePath();
        write(server, file);
        ModernServer first = bots();
        if (this == first) {
            return new ModernStates(file, file);
        }
        Path own = file.resolveSibling(name + "-" + first.release + ".tsv");
        try (TestServer bots = first.in("server-" + name)) {
            bots.start(null);
            write(bots, own);
        }
        return new ModernStates(own, file);
    }

    /** How often Cryon has set a player back, as {@code /cryon info} says. */
    public static int setBacks(TestServer server, String name) throws IOException, InterruptedException {
        int from = server.lines();
        server.command("cryon info " + name);
        Matcher m = SETBACKS.matcher(server.output(server.waitFor(SETBACKS, 10, from)).get(0));
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static void write(TestServer server, Path file) throws IOException, InterruptedException {
        server.command("livestates " + file);
        server.waitFor(WRITTEN, 30);
    }

    /** Haste in place of the digging speed, and an item's components as the tag that 1.20.4 has for them. */
    private static String before1205(String command) {
        Matcher speed = BREAK_SPEED.matcher(command);
        if (speed.matches()) {
            int haste = Math.round((Float.parseFloat(speed.group(2)) - 1.0F) / 0.2F);
            return haste == 0 ? "effect clear " + speed.group(1) + " minecraft:haste"
                    : "effect give " + speed.group(1) + " minecraft:haste infinite " + (haste - 1) + " true";
        }
        return command.replace("[unbreakable={}", "{Unbreakable:1b").replace("[enchantments", "{enchantments")
                .replaceAll("enchantments=\\{(\"[a-z_:]+\"):(\\d+)}]", "Enchantments:[{id:$1,lvl:$2s}]}")
                .replaceAll(",count:(\\d+)}", ",Count:$1b}").replace("1b]", "1b}")
                .replaceAll("\\[potion_contents=\\{potion:(\"[a-z_:]+\")}(,max_stack_size=\\d+)?]", "{Potion:$1}");
    }

    /** A command of 1.21.11 as this release has it. */
    private String command(String command) {
        String c = command;
        if (compareTo(V1_21_11) < 0) {
            c = c.replace("gamerule block_drops", "gamerule doTileDrops").replace("gamerule spawn_mobs", "gamerule doMobSpawning")
                    .replace("gamerule mob_griefing", "gamerule mobGriefing");
        }
        if (compareTo(V1_21_4) <= 0) {
            // A block set without "strict" takes the shape that fits the blocks beside it.
            c = c.replaceFirst("^((?:setblock|fill) .*) strict$", "$1");
        }
        if (compareTo(V1_20_6) <= 0) {
            c = c.replace("heavy_core", "lantern"); // an experiment there
        }
        if (!hasReachAttributes()) {
            c = before1205(c);
        }
        return compareTo(V1_21_1) > 0 ? c : c.replace("run rotate @s", "run tp @s ~ ~ ~")
                .replaceFirst("minecraft:(block_break_speed|sneaking_speed) ", "minecraft:player.$1 ")
                .replaceFirst("minecraft:(movement_speed|knockback_resistance|attack_speed) ", "minecraft:generic.$1 ");
    }
}
