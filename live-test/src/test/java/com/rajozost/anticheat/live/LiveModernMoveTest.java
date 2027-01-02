package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Connection;
import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The movement checks on a modern server ({@code -Dlive.scenario=modern}, {@link ModernServer}): players that move as a
 * 1.21.11 client does ({@link ModernRunner}) over every kind of block, through water, lava and cobwebs, up ladders, raise
 * a shield, run into each other and build, while the server teleports and pushes them and changes their effects and their
 * speed. None of them may be flagged for anything; those that change their own move must be.
 */
class LiveModernMoveTest {

    private static final long SECONDS = Long.getLong("live.move.seconds", 60L);
    private static final int[] FROM = {-262, ModernServer.GROUND, -270};
    private static final int WIDTH = 26;
    private static final long SEEN_NANOS = 120_000_000_000L;
    private static final int COWS = 16;
    private static final int BOATS = 16;
    /** Rows of single blocks, of pools and floors, and those the players build in. */
    private static final int SHAPES = 13;
    private static final int POOLS = 19;
    private static final int BUILT = 6;
    private static final int LENGTH = SHAPES + POOLS + BUILT;
    private static final int WALL = 7;
    private static final float DIG_SPEED = 4.0F;
    /** Of an honest one's moving ticks: a builder is often beside a block that may be there or not. */
    private static final double MIN_JUDGED = 0.2D;
    /** Of those of all of them. */
    private static final double MIN_JUDGED_TOGETHER = 0.5D;
    private static final Pattern JUDGED = Pattern.compile("Session of (\\S+) closed: .*, (\\d+) of \\d+ moves judged");
    private static final List<String> MOVES = Arrays.asList("SPEED", "HOVER", "HIGH_JUMP", "NO_KNOCKBACK", "CLIMB",
            "FAKE_FALL", "KEEP_FALL", "NO_SLOW");
    /** How high the one that denies its falls is dropped from, how often, and what vanilla takes for each. */
    private static final int DROP = 10;
    private static final int DROPS = 3;
    private static final int DROP_DAMAGE = DROP - 3;
    /** From one to the next. Lying still, an older client sends a packet a second, and the landing waits for two. */
    private static final long DROP_MS = Protocols.sendsTickEnd(Connection.BOTS) ? 3000L : 7000L;
    private static final int MIN_CHEATED = 5;
    private static final int MIN_FLAGS = 3;
    /**
     * Of its positions on the ground: a block it broke itself is gone for the server a trip later, and the other way.
     * They have 99 %, one on a server that hung for ten seconds 95 %.
     */
    private static final double STANDS = 0.9D;
    private static final String CLICKER = "CLICK_PLAYERS";
    private static final List<String> CLICKS = Arrays.asList("DIG_THROUGH", "FAST_BREAK", "CLICK_AIR", "MIDDLE",
            CLICKER);
    /** The floor's strips, two blocks wide. */
    /** By the rod of the angler beside the arena, the honest runners together (it hardly reaches one that built itself in). */
    private static final int MIN_PULLS = 30;
    private static final String[] FLOORS = {"soul_sand", "honey_block", "slime_block", "ice", "blue_ice", "mud", "magma_block"};

    @Test
    void runnersAndCheaters() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        ModernServer on = ModernServer.chosen();
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Bevægelse på en moderne server (" + on + ")\n\n");
        long seed = Long.getLong("live.move.seed", 1L);
        Map<String, ModernRunner> runners = new LinkedHashMap<>();
        Map<String, Integer> judged = new HashMap<>();
        for (String name : new String[] {"LegitNear", "LegitFar", "LegitNear2", "LegitFar2"}) {
            runners.put(name, new ModernRunner(DIG_SPEED, seed + runners.size(), ModernRunner.Cheat.NONE));
        }
        for (ModernRunner.Cheat cheat : ModernRunner.Cheat.values()) {
            if (cheat != ModernRunner.Cheat.NONE) {
                runners.put(cheat.name(), new ModernRunner(DIG_SPEED, seed + runners.size(), cheat));
            }
        }
        runners.values().forEach(r -> r.pickaxe(on.pickaxeSpeed()));
        try (TestServer server = on.in("server-modern-move")) {
            server.mobs();
            server.start("checks:\n  Movement:\n    rules:\n      GroundSpoofA:\n        mitigate: true\n"); // noFall
            server.command("gamerule spawn_mobs false");
            ModernStates names = on.states(server, "modern-move-states");
            try (LagProxy near = new LagProxy(server.joinPort(), new LagProxy.Profile("near", 25, 10, 0.0D), seed);
                 LagProxy far = new LagProxy(server.joinPort(), new LagProxy.Profile("far", 90, 30, 0.5D), seed + 1)) {
                run(server, names, runners, new LagProxy[] {near, far}, seed, judged, problems);
            }
            for (Map.Entry<String, ModernRunner> e : runners.entrySet()) {
                Files.write(dir.resolve("modern-move-" + e.getKey() + ".txt"), e.getValue().ticks(), StandardCharsets.UTF_8);
            }
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() || l.contains("Could not set the block")
                        || l.contains("Unknown block") || l.contains("LIVEBLOCKS java") || l.contains("<--[HERE]")) {
                    problems.add("server log: " + l.trim());
                }
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            flags(v, runners, judged, problems, report);
            FlagWindow.print(server.dataFolder().resolve("traces"), v, "Legit");
            traces(server.dataFolder().resolve("traces"), problems, report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-move-report" + on.suffix() + ".md"),
                report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    /** The traces hold the blocks the players stood on. */
    private static void traces(Path dir, List<String> problems, StringBuilder report) throws IOException {
        List<Path> files;
        try (Stream<Path> all = Files.list(dir)) {
            files = all.filter(f -> f.getFileName().toString().contains("_Legit")).sorted().collect(Collectors.toList());
        }
        if (files.isEmpty()) {
            problems.add("no trace of an honest player");
        }
        for (Path file : files) {
            TracedBlocks t = new TracedBlocks(file);
            report.append("- ").append(file.getFileName()).append(": ").append(t.blocks).append(" blokke, ")
                    .append(t.held).append(" af ").append(t.stands).append(" gange på jorden står spilleren på en\n");
            if (t.unnamed > 0 || t.stands < 100 || t.held < STANDS * t.stands) {
                problems.add(file.getFileName() + ": " + t.unnamed + " unnamed blocks, stands on one " + t.held + " of "
                        + t.stands + " times");
            }
        }
    }

    private static void run(TestServer server, ModernStates states, Map<String, ModernRunner> runners, LagProxy[] links,
                            long seed, Map<String, Integer> judged, List<String> problems) throws Exception {
        Random random = new Random(seed);
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, ModernRunner> e : runners.entrySet()) {
            e.getValue().region(states, FROM[0], FROM[1], FROM[2] + LENGTH - BUILT, WIDTH, 3, BUILT);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            // On a shaky link the server seldom knows an older client's tick, and with it who stood in the way of a click.
            LagProxy link = links[e.getKey().equals(CLICKER) ? 0 : clients.size() % links.length];
            clients.add(new ModernClient("127.0.0.1", link.port, e.getKey(), e.getValue()));
        }
        server.awaitJoined(clients);
        server.command("gamerule block_drops false");
        server.command("gamerule mob_griefing false");
        server.command("tp @a " + (FROM[0] - 8) + " " + FROM[1] + " " + (FROM[2] - 8));
        Thread.sleep(2000L);
        arena(server);
        cows(server, random, problems);
        boats(server, random);
        LiveModernPhaseTest.ready(server, clients, DIG_SPEED);
        for (ModernClient c : clients) {
            server.command("effect give " + c.name + " minecraft:fire_resistance infinite 0 true");
            server.command("effect give " + c.name + " minecraft:water_breathing infinite 0 true");
            server.command("effect give " + c.name + " minecraft:resistance infinite 4 true");
            LiveModernPhaseTest.items(server, c, ModernServer.chosen().pickaxe());
            boolean light = c.name.startsWith("Legit") && c.name.endsWith("2") && ModernServer.chosen().hasUseEffects();
            server.command("item replace entity " + c.name + " weapon.offhand with shield[unbreakable={}"
                    + (light ? ",use_effects={speed_multiplier:0.5}]" : "]"));
            runners.get(c.name).usePace(light ? 0.5F : 0.2F);
            inside(server, c, random);
        }
        Thread.sleep(2000L);
        untilSeen(runners);
        for (Map.Entry<String, ModernRunner> e : runners.entrySet()) {
            e.getValue().moves(true);
            e.getValue().on(true);
        }
        ModernClient angler = angler(server, runners);
        server.command("livekb start 23,31,47 1 0.35 0.4 0.25 " + String.join(" ", runners.keySet()));
        ServerStops stops = ServerStops.start(server, 0L, ServerStops.Kind.NONE);
        long steps = SECONDS * 4;
        for (long s = 0; s < steps; s++) {
            ModernClient c = clients.get((int) (s % clients.size()));
            change(server, c, random);
            Thread.sleep(250L);
        }
        untilAllCheated(server, runners, clients, random);
        System.out.print(stops.end());
        server.command("livekb stop");
        angler.disconnect();
        for (ModernRunner r : runners.values()) {
            r.on(false);
            r.moves(false);
        }
        Thread.sleep(1500L);
        setBacks(server, runners, problems);
        noFall(server, runners.get("NO_FALL"), problems);
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
        for (String l : server.output(0)) {
            Matcher m = JUDGED.matcher(l);
            if (m.find()) {
                judged.put(m.group(1), Integer.parseInt(m.group(2)));
            }
        }
    }

    /** Under load a server takes its time to send the lane, and nobody judges what a client does where it sees nothing. */
    private static void untilSeen(Map<String, ModernRunner> runners) throws InterruptedException {
        long from = System.nanoTime();
        while (!runners.values().stream()
                .allMatch(r -> r.sees(FROM[0], FROM[2], FROM[0] + WIDTH - 1, FROM[2] + LENGTH - 1))) {
            if (System.nanoTime() - from > SEEN_NANOS) {
                throw new IllegalStateException("the server did not send everybody the lane");
            }
            Thread.sleep(200L);
        }
        System.out.println("the lane came after " + (System.nanoTime() - from) / 1_000_000L + " ms");
    }

    /** The server puts who moves as no client can back, and no one else. */
    private static void setBacks(TestServer server, Map<String, ModernRunner> runners, List<String> problems)
            throws Exception {
        for (String name : runners.keySet()) {
            int setbacks = ModernServer.setBacks(server, name);
            System.out.println(name + " setbacks " + setbacks);
            if (MOVES.contains(name) && setbacks == 0 || name.startsWith("Legit") && setbacks > 0) {
                problems.add(name + " was set back " + setbacks + " times");
            }
        }
    }

    /** Falls that a client denies hurt all the same, but for the tick after the teleport where that is not sure. */
    private static void noFall(TestServer server, ModernRunner runner, List<String> problems) throws Exception {
        server.command("effect clear NO_FALL");
        // Its run may have ended in lava: what still burns it is no fall.
        server.command("effect give NO_FALL minecraft:fire_resistance 60 0 true");
        server.command("livehurts NO_FALL");
        int from = server.lines();
        float before = runner.hurt();
        for (int i = 0; i < DROPS; i++) {
            server.command("effect give NO_FALL minecraft:instant_health 1 4 true");
            server.command("tp NO_FALL " + (FROM[0] - 8) + " " + (FROM[1] + DROP) + " " + (FROM[2] - 8));
            Thread.sleep(DROP_MS);
        }
        float hurt = runner.hurt() - before;
        System.out.println("NO_FALL lost " + hurt + " health in " + DROPS + " falls");
        if (hurt < DROPS * (DROP_DAMAGE - 1) || hurt > DROPS * DROP_DAMAGE + 1) {
            StringBuilder by = new StringBuilder();
            for (String l : server.output(from)) {
                by.append(l.contains("LIVEHURT") ? l.substring(l.indexOf("LIVEHURT") + 8) + ";" : "");
            }
            problems.add("NO_FALL lost " + hurt + " health in " + DROPS + " falls of " + DROP + " blocks:" + by);
        }
    }

    /**
     * Who found next to nothing to cheat with by chance is sent back until it has, for twice as long again at the most.
     * The one that clicks through others goes on until one of those clicks is flagged: among runners, who stands where is
     * known well enough in three to four of ten.
     */
    private static void untilAllCheated(TestServer server, Map<String, ModernRunner> runners, List<ModernClient> clients,
                                        Random random) throws Exception {
        boolean all = false;
        for (int s = 0; s < 2 * SECONDS && !all; s += 2) {
            all = !Violations.read(server.dataFolder().resolve("violations.log")).of(CLICKER).isEmpty();
            for (ModernClient c : clients) {
                ModernRunner r = runners.get(c.name);
                if (!c.name.startsWith("Legit") && r.cheated() < 2 * MIN_CHEATED) {
                    inside(server, c, random);
                    all = false;
                }
            }
            Thread.sleep(all ? 0L : 2000L);
        }
    }

    /** They walk about among the runners, who push through them. */
    private static void cows(TestServer server, Random random, List<String> problems) throws Exception {
        for (int i = 0; i < COWS; i++) {
            server.command("summon minecraft:cow " + (FROM[0] + 1 + random.nextInt(WIDTH - 2) + 0.5D) + " " + (FROM[1] + 3) + " "
                    + (FROM[2] + 1 + random.nextInt(LENGTH - 2) + 0.5D) + " {PersistenceRequired:1b,Invulnerable:1b}");
        }
        Thread.sleep(1000L);
        int before = server.output(0).size();
        server.command("tag @e[type=minecraft:cow] add seen");
        Thread.sleep(500L);
        if (server.output(before).stream().noneMatch(l -> l.contains(" " + COWS + " entities"))) {
            problems.add("the server did not keep the " + COWS + " cows");
        }
    }

    /** At rest where nobody runs into them, and on their way after that: a server moves a boat a player pushes. */
    private static void boats(TestServer server, Random random) throws Exception {
        for (int i = 0; i < BOATS; i++) {
            server.command("summon " + ModernServer.chosen().boat() + " " + (FROM[0] + 2 + random.nextInt(WIDTH - 4)) + " "
                    + (FROM[1] + 3) + " " + (FROM[2] + 2 + random.nextInt(LENGTH - 4)) + " {Invulnerable:1b,UUID:[I;0,"
                    + ModernPlayer.BOAT + ",-2147483648," + i + "]}");
        }
    }

    /** Beside the arena: reels in a hook that holds one of the honest runners, again and again. */
    private static ModernClient angler(TestServer server, Map<String, ModernRunner> runners) throws Exception {
        ModernCaster caster = new ModernCaster();
        ModernClient angler = new ModernClient("127.0.0.1", server.joinPort(), "Angler", caster);
        server.awaitJoined(Collections.singletonList(angler));
        double[] at = {FROM[0] - 3.5D, FROM[1], FROM[2] + LENGTH / 2 + 0.5D};
        server.command("tp Angler " + at[0] + " " + at[1] + " " + at[2]);
        server.command("item replace entity Angler weapon.mainhand with fishing_rod[unbreakable={}]");
        StringBuilder names = new StringBuilder();
        for (Map.Entry<String, ModernRunner> e : runners.entrySet()) {
            if (e.getKey().startsWith("Legit")) {
                e.getValue().hooked.angler(at[0], at[1], at[2]);
                names.append(' ').append(e.getKey());
            }
        }
        server.command("liverod Angler" + names);
        Thread.sleep(1000L);
        caster.on(true);
        return angler;
    }

    /** Every third time to where they build; one that cheats with its clicks always, as it finds none elsewhere. */
    private static void inside(TestServer server, ModernClient c, Random random) throws Exception {
        boolean clicks = CLICKS.contains(c.name);
        int row = random.nextInt(3) == 0 || clicks ? LENGTH - 1 - random.nextInt(BUILT) : 1 + random.nextInt(LENGTH - 2);
        server.command("tp " + c.name + " " + (FROM[0] + 1 + random.nextInt(WIDTH - 2) + 0.5D) + " " + (FROM[1] + 4) + " "
                + (FROM[2] + row + 0.5D));
    }

    /** What a server does to one player. */
    private static void change(TestServer server, ModernClient c, Random random) throws Exception {
        String name = c.name;
        int what = random.nextInt(14);
        boolean attributes = ModernServer.chosen().hasGearAttributes();
        if (what < 3) {
            inside(server, c, random);
        } else if (what == 3) {
            // Relative: it keeps its motion and its look. Or its head is turned, and nothing else.
            server.command("execute as " + name + " at @s run " + (random.nextBoolean() ? "tp @s ~ ~0.75 ~"
                    : "rotate @s ~" + (random.nextInt(60) - 30) + " ~" + (random.nextInt(20) - 10)));
        } else if (what == 4) {
            server.command("effect give " + name + " minecraft:speed 5 " + random.nextInt(3) + " true");
        } else if (what == 5) {
            server.command("effect give " + name + " minecraft:jump_boost 5 " + random.nextInt(3) + " true");
        } else if (what == 6) {
            server.command("effect give " + name + " minecraft:slowness 5 " + random.nextInt(2) + " true");
        } else if (what == 7) {
            server.command("attribute " + name + " minecraft:movement_speed base set " + (random.nextBoolean() ? 0.1D : 0.13D));
        } else if (what == 8 && attributes) {
            server.command("attribute " + name + " minecraft:sneaking_speed base set " + (random.nextBoolean() ? 0.3D : 0.6D));
        } else if (what == 9) {
            // Bursts at once and throws who is near.
            server.command("execute at " + name + " run summon minecraft:" + (attributes
                    ? "wind_charge ~0.4 ~0.3 ~ {Motion:[0.0,-1.0,0.0]}"
                    : "creeper ~0.4 ~0.3 ~ {ignited:1b,Fuse:0s,ExplosionRadius:1b}"));
        } else if (what == 10) {
            server.command("item replace entity " + name + " armor.feet with " + (random.nextInt(3) == 0 ? "air"
                    : "diamond_boots[unbreakable={},enchantments={\"minecraft:" + (random.nextBoolean() ? "soul_speed"
                    : "depth_strider") + "\":" + (1 + random.nextInt(3)) + "}]"));
        } else if (what == 11) {
            server.command("item replace entity " + name + " armor.legs with " + (random.nextInt(3) == 0 ? "air"
                    : "diamond_leggings[unbreakable={},enchantments={\"minecraft:swift_sneak\":" + (1 + random.nextInt(3))
                    + "}]"));
        } else {
            LiveModernPhaseTest.items(server, c, pickaxe(random));
        }
    }

    /** Now and then with Efficiency, which a bot of a release that has it as an attribute knows of. */
    private static String pickaxe(Random random) {
        String item = ModernServer.chosen().pickaxe();
        return Connection.BOTS < Protocols.V1_21 || random.nextBoolean() ? item
                : item + "[enchantments={\"minecraft:efficiency\":" + (1 + random.nextInt(5)) + "}]";
    }

    private static void arena(TestServer server) throws Exception {
        int x0 = FROM[0];
        int y0 = FROM[1];
        int z0 = FROM[2];
        int x1 = x0 + WIDTH;
        int z1 = z0 + LENGTH;
        for (int[] w : new int[][] {{x0 - 1, z0 - 1, x1, z0 - 1}, {x0 - 1, z1, x1, z1}, {x0 - 1, z0, x0 - 1, z1 - 1},
                {x1, z0, x1, z1 - 1}}) {
            fill(server, w[0], y0, w[1], w[2], y0 + WALL - 1, w[3], "stone");
        }
        int cell = 0;
        for (String shape : LiveModernPhaseTest.SHAPES) {
            int row = cell * 2 / WIDTH;
            set(server, x0 + cell * 2 % WIDTH + row % 2, y0, z0 + 2 * row, shape);
            cell++;
        }
        int z = z0 + SHAPES;
        // A deep pool with columns of bubbles, up and down, and steps out of it.
        fill(server, x0, y0 - 3, z, x0 + 6, y0 - 1, z + 6, "water");
        set(server, x0 + 1, y0 - 4, z + 1, "soul_sand");
        fill(server, x0 + 1, y0 - 3, z + 1, x0 + 1, y0 - 1, z + 1, "bubble_column[drag=false]");
        set(server, x0 + 5, y0 - 4, z + 5, "magma_block");
        fill(server, x0 + 5, y0 - 3, z + 5, x0 + 5, y0 - 1, z + 5, "bubble_column[drag=true]");
        set(server, x0 + 3, y0 - 1, z, "oak_stairs[facing=north,waterlogged=true]");
        set(server, x0 + 3, y0 - 1, z + 3, "oak_slab[type=bottom,waterlogged=true]");
        // Water and lava that flow in a basin a block high.
        fill(server, x0 + 8, y0, z, x0 + 14, y0, z + 6, "stone");
        fill(server, x0 + 9, y0, z + 1, x0 + 13, y0, z + 5, "air");
        fill(server, x0 + 17, y0, z, x0 + 22, y0, z + 5, "stone");
        fill(server, x0 + 18, y0, z + 1, x0 + 21, y0, z + 4, "air");
        flow(server, x0 + 9, y0, z + 1, "water");
        flow(server, x0 + 18, y0, z + 1, "lava");
        for (int i = 0; i < FLOORS.length; i++) {
            fill(server, x0 + 3 * i + 1, y0 - 1, z + 8, x0 + 3 * i + 2, y0 - 1, z + 11, FLOORS[i]);
        }
        fill(server, x0 + 22, y0, z + 8, x0 + 23, y0 + 1, z + 9, "cobweb");
        fill(server, x0 + 22, y0, z + 11, x0 + 23, y0, z + 12, "sweet_berry_bush[age=3]");
        // A tower with a ladder, vines and an open trapdoor over the ladder.
        fill(server, x0 + 3, y0, z + 14, x0 + 4, y0 + 4, z + 15, "stone");
        fill(server, x0 + 3, y0, z + 13, x0 + 3, y0 + 3, z + 13, "ladder[facing=north]");
        set(server, x0 + 3, y0 + 4, z + 13, "oak_trapdoor[facing=north,open=true]");
        fill(server, x0 + 5, y0, z + 14, x0 + 5, y0 + 4, z + 15, "vine[west=true]");
        // Stairs up to a floor, whose underside is too low to stand under at one end and to sneak under at the other.
        for (int i = 0; i < 4; i++) {
            fill(server, x0 + 8 + i, y0 + i, z + 13, x0 + 8 + i, y0 + i, z + 15, "oak_stairs[facing=east]");
        }
        fill(server, x0 + 12, y0 + 3, z + 13, x0 + 15, y0 + 3, z + 15, "stone");
        fill(server, x0 + 12, y0 + 1, z + 13, x0 + 13, y0 + 1, z + 15, "oak_slab[type=top]");
        fill(server, x0 + 17, y0 + 1, z + 13, x0 + 19, y0 + 1, z + 15, "stone");
        fill(server, x0 + 17, y0 + 2, z + 13, x0 + 19, y0 + 2, z + 15, "snow[layers=5]");
        fill(server, x0 + 21, y0, z + 14, x0 + 24, y0, z + 15, "white_bed[part=foot,facing=east]");
        fill(server, x0 + 6, y0, z + 17, x0 + 20, y0, z + 17, "oak_fence[east=true,west=true]");
        fill(server, x0 + 10, y0, z + 17, x0 + 11, y0, z + 17, "air");
        Thread.sleep(3000L);
    }

    private static void fill(TestServer server, int x, int y, int z, int x2, int y2, int z2, String block) throws Exception {
        server.command("fill " + x + " " + y + " " + z + " " + x2 + " " + y2 + " " + z2 + " minecraft:" + block + " strict");
    }

    private static void set(TestServer server, int x, int y, int z, String block) throws Exception {
        server.command("setblock " + x + " " + y + " " + z + " minecraft:" + block + " strict");
    }

    /** With updates: it runs. */
    private static void flow(TestServer server, int x, int y, int z, String liquid) throws Exception {
        server.command("setblock " + x + " " + y + " " + z + " minecraft:" + liquid);
    }

    private static void flags(Violations v, Map<String, ModernRunner> runners, Map<String, Integer> judged,
                              List<String> problems, StringBuilder report) {
        int walked = runners.values().stream().mapToInt(ModernRunner::walked).sum();
        int all = runners.keySet().stream().mapToInt(name -> judged.getOrDefault(name, 0)).sum();
        if (all < walked * MIN_JUDGED_TOGETHER) {
            problems.add("only " + all + " of " + walked + " ticks were judged");
        }
        int pulls = runners.entrySet().stream().filter(e -> e.getKey().startsWith("Legit"))
                .mapToInt(e -> e.getValue().hooked.pulled()).sum();
        if (pulls < MIN_PULLS) {
            problems.add("the honest runners were pulled only " + pulls + " times");
        }
        for (Map.Entry<String, ModernRunner> e : runners.entrySet()) {
            ModernRunner r = e.getValue();
            Map<String, Integer> seen = v.byCheck(e.getKey());
            report.append("- ").append(e.getKey()).append(": ").append(r.walked()).append(" ticks i bevægelse (")
                    .append(judged.get(e.getKey())).append(" bedømt, ").append(r.unsure()).append(" usikre), ")
                    .append(r.knocked()).append(" skub, ").append(r.hooked.pulled()).append(" ryk med en fiskestang, ").append(r.used()).append(" gange skjold, ")
                    .append(r.clickedOn()).append(" klik med det, ").append(r.places()).append(" placeringer, ").append(r.digs())
                    .append(" gravet, ").append(r.onBoats()).append(" ticks på en båd, ").append(r.cheated()).append(" ticks snydt: ").append(seen).append('\n');
            if (r.walked() < SECONDS * 8) {
                problems.add(e.getKey() + " hardly moved: " + r.walked() + " ticks");
            }
            boolean cheats = !e.getKey().startsWith("Legit");
            if (!cheats && judged.getOrDefault(e.getKey(), 0) < r.walked() * MIN_JUDGED) {
                problems.add(e.getKey() + " was judged in " + judged.get(e.getKey()) + " of " + r.walked() + " ticks");
            }
            if (cheats && r.cheated() < MIN_CHEATED) {
                problems.add(e.getKey() + " hardly cheated: " + r.cheated() + " ticks");
            }
            boolean middle = e.getKey().equals("MIDDLE"); // ScaffoldE confirms at the second click in a row
            boolean once = middle || e.getKey().equals(CLICKER);
            int flags = middle ? seen.getOrDefault("ScaffoldE", 0)
                    : seen.values().stream().mapToInt(Integer::intValue).sum();
            if (cheats && flags < (once ? 1 : MIN_FLAGS)) {
                problems.add(e.getKey() + " cheated " + r.cheated() + " ticks, flagged " + flags);
            }
            for (Violations.Entry f : v.of(e.getKey())) {
                if (!cheats) {
                    problems.add("legit client flagged: " + f.line);
                }
            }
        }
    }
}
