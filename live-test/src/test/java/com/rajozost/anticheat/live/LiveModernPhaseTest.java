package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Phase on a real Paper 1.21.11 (docs/checks/phase.md): 1.21.11 clients with lag run through an arena
 * ({@link ModernWalker}). One half holds a block of every sort of shape, the other is dug and built in by the clients
 * and by the server, which also refuses some of their clicks, shows them blocks that are not there and sends chunks
 * again. The legit ones may not be flagged at all; those that walk through walls and fall through floors must be.
 * {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-phase-report.md}.
 */
class LiveModernPhaseTest {

    private static final long SECONDS = Long.getLong("live.phase.seconds", 60L);
    /** The arena's inside, on the floor of the flat world; the walls are around it. */
    static final int[] FROM = {-262, -60, -264};
    static final int WIDTH = 13;
    static final int LENGTH = 14;
    /** Its last rows, in z, are for the clients and the server to change, up to this height. */
    static final int CHANGED = 6;
    static final int HEIGHT = 3;
    static final int WALL = 5;
    static final int CANCELLED_PERCENT = 25;
    static final float DIG_SPEED = 4.0F;
    /** Most blocks break at once, but none do in the air and few under water. */
    private static final float FAST = 20.0F;
    /** Of the times a cheater cheats: the server puts it back, or the block may have changed. */
    private static final double CAUGHT = 0.6D;
    static final String[] SHAPES = {
        "oak_fence[east=true]", "oak_fence[north=true,south=true]", "cobblestone_wall[up=true]",
        "cobblestone_wall[up=false,north=low,south=low]", "cobblestone_wall[up=true,east=tall,west=low]",
        "oak_fence_gate[facing=north,open=false]", "oak_fence_gate[facing=east,open=true]",
        "glass_pane[east=true,west=true]", "iron_bars[north=true]", "iron_bars",
        "oak_stairs[facing=north,shape=straight]", "oak_stairs[facing=east,shape=inner_left]",
        "oak_stairs[facing=south,shape=outer_right]", "oak_stairs[facing=west,half=top,shape=straight]",
        "oak_slab[type=bottom]", "oak_slab[type=top]", "oak_slab[type=double]", "snow[layers=2]", "snow[layers=6]",
        "white_carpet", "oak_trapdoor[half=bottom,open=false]", "oak_trapdoor[half=top,open=false]",
        "oak_trapdoor[facing=east,open=true]", "chest", "chest[facing=east,type=left]", "ender_chest",
        "anvil[facing=north]", "anvil[facing=east]", "hopper", "hopper[facing=west]", "cauldron", "composter",
        "brewing_stand", "lectern", "bell[attachment=floor]", "lantern", "campfire[lit=false]", "stonecutter",
        "grindstone[face=floor]", "turtle_egg[eggs=4]", "candle[candles=3]", "flower_pot", "farmland", "dirt_path",
        "soul_sand", "honey_block", "slime_block", "ladder[facing=north]", "ladder[facing=west]", "end_rod", "conduit",
        "daylight_detector", "enchanting_table", "end_portal_frame[eye=true]", "cake[bites=3]", "azalea",
        "piston[facing=up,extended=true]", "piston[facing=east,extended=true]", "piston_head[facing=north]",
        "skeleton_skull", "decorated_pot", "heavy_core", "lily_pad", "white_bed[part=foot,facing=east]", "repeater",
        "stone", "ice", "sniffer_egg", "amethyst_cluster[facing=up]", "cocoa[age=2,facing=south]", "beehive",
        "lightning_rod[facing=up]", "chorus_plant[up=true]", "sea_pickle[pickles=4]", "small_dripleaf"};
    private static final String[] DOORS = {"facing=east,open=false,hinge=left", "facing=east,open=true,hinge=left",
        "facing=north,open=false,hinge=right", "facing=south,open=true,hinge=right"};

    @Test
    void walkersAndPhasers() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path states = dir.resolve("modern-phase-states.tsv").toAbsolutePath();
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Phase på en moderne server (Paper 1.21.11)\n\n");
        long seed = Long.getLong("live.phase.seed", 1L);
        Map<String, ModernWalker> walkers = new LinkedHashMap<>();
        walkers.put("LegitNear", new ModernWalker(FAST, seed, ModernWalker.Cheat.NONE));
        walkers.put("LegitFar", new ModernWalker(FAST, seed + 1, ModernWalker.Cheat.NONE));
        walkers.put("Walls", new ModernWalker(FAST, seed + 2, ModernWalker.Cheat.WALLS));
        walkers.put("Floors", new ModernWalker(FAST, seed + 3, ModernWalker.Cheat.FLOORS));
        try (TestServer server = TestServer.modern(dir.resolve("server-modern-phase"), cache, java,
                Paths.get(System.getProperty("live.plugin")))
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=-60")
                .helper(Paths.get(System.getProperty("live.helper")))) {
            server.start(null);
            server.command("livestates " + states);
            server.waitFor(Pattern.compile("LIVESTATES written"), 30);
            ModernWorld.States names = new ModernWorld.States(states);
            Path said = dir.resolve("modern-phase-blocks.txt").toAbsolutePath();
            try (LagProxy near = new LagProxy(server.port, new LagProxy.Profile("near", 25, 10, 0.0D), seed);
                 LagProxy far = new LagProxy(server.port, new LagProxy.Profile("far", 90, 30, 0.5D), seed + 1)) {
                walk(server, names, said, walkers, new LagProxy[] {near, far, near, far}, problems, report);
            }
            for (Map.Entry<String, ModernWalker> e : walkers.entrySet()) {
                Files.write(dir.resolve("modern-phase-" + e.getKey() + ".txt"), e.getValue().log(), StandardCharsets.UTF_8);
            }
            LiveModernBlocksTest.compare(names, said, walkers, problems, report);
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() || l.contains("Could not set the block")
                        || l.contains("Unknown block") || l.contains("LIVEBLOCKS java")) {
                    problems.add("server log: " + l.trim());
                }
            }
            flags(Violations.read(server.dataFolder().resolve("violations.log")), walkers, problems, report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-phase-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void walk(TestServer server, ModernWorld.States states, Path said, Map<String, ModernWalker> walkers,
                             LagProxy[] links, List<String> problems, StringBuilder report) throws Exception {
        Random random = new Random(1L);
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, ModernWalker> e : walkers.entrySet()) {
            e.getValue().region(states, FROM[0], FROM[1], FROM[2] + LENGTH - CHANGED, WIDTH, HEIGHT, CHANGED);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            clients.add(new ModernClient("127.0.0.1", links[clients.size()].port, e.getKey(), e.getValue()));
        }
        Thread.sleep(5000L);
        server.command("gamerule block_drops false");
        server.command("tp @a " + FROM[0] + " " + (FROM[1] + 20) + " " + FROM[2]);
        Thread.sleep(2000L);
        arena(server);
        ready(server, clients, FAST);
        server.command("liveblocks start " + said + " " + FROM[0] + " " + FROM[1] + " " + (FROM[2] + LENGTH - CHANGED)
                + " " + WIDTH + " " + HEIGHT + " " + CHANGED + " " + CANCELLED_PERCENT + " 7 "
                + String.join(" ", walkers.keySet()));
        server.waitFor(Pattern.compile("LIVEBLOCKS started"), 10);
        for (long s = 0; s < SECONDS; s += 10) {
            for (ModernClient c : clients) {
                // Above the blocks: those that left the arena are back in it.
                server.command("tp " + c.name + " " + (FROM[0] + random.nextInt(WIDTH) + 0.5D) + " " + (FROM[1] + WALL)
                        + " " + (FROM[2] + random.nextInt(LENGTH) + 0.5D));
                items(server, c);
            }
            for (ModernWalker w : walkers.values()) {
                w.on(true);
            }
            for (int i = 0; i < 10; i++) {
                water(server);
            }
        }
        for (ModernWalker w : walkers.values()) {
            w.on(false);
        }
        int line = server.lines();
        server.command("liveblocks stop");
        int stopped = server.waitFor(Pattern.compile("LIVEBLOCKS stopped"), 10, line);
        String did = server.output(0).get(stopped);
        report.append("- Serveren: ").append(did.substring(did.indexOf("stopped: ") + 9)).append('\n');
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(c.name + " lost its connection: " + c.closed());
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
    }

    /**
     * What a {@link ModernWalker} is rightly flagged for: it clicks the middle of a block's side without a look at it, and
     * only its collisions and steps are the client's, not its speed ({@link LiveModernMoveTest} has those that move right).
     */
    static final Set<String> UNLIKE_A_PLAYER = new HashSet<>(Arrays.asList("InteractA", "InteractD", "InteractE",
            "InteractF", "NukerB", "ScaffoldF", "ScaffoldH", "PredictionA"));

    /**
     * A second: water stands at the height of their eyes, and is gone again. The server digs slowly in it, a client that
     * has not got it yet does not.
     */
    private static void water(TestServer server) throws Exception {
        String arena = "fill " + FROM[0] + " " + (FROM[1] + 1) + " " + FROM[2] + " " + (FROM[0] + WIDTH - 1) + " "
                + (FROM[1] + 2) + " " + (FROM[2] + LENGTH - 1);
        server.command(arena + " water replace air strict");
        Thread.sleep(500L);
        server.command(arena + " air replace water strict");
        Thread.sleep(500L);
    }

    /** Survival, but nothing hurts them. */
    static void ready(TestServer server, List<ModernClient> clients, float digSpeed) throws Exception {
        for (ModernClient c : clients) {
            server.command("gamemode survival " + c.name);
            server.command("effect give " + c.name + " minecraft:resistance infinite 255 true");
            server.command("effect give " + c.name + " minecraft:saturation infinite 255 true");
            server.command("attribute " + c.name + " minecraft:block_break_speed base set " + digSpeed);
        }
    }

    static void items(TestServer server, ModernClient c) throws Exception {
        server.command("item replace entity " + c.name + " hotbar.0 with diamond_pickaxe");
        for (int i = 0; i < ModernBuilder.ITEMS.length; i++) {
            server.command("item replace entity " + c.name + " hotbar." + (i + 1) + " with " + ModernBuilder.ITEMS[i]
                    + " 64");
        }
    }

    static void arena(TestServer server) throws Exception {
        int x1 = FROM[0] + WIDTH;
        int z1 = FROM[2] + LENGTH;
        for (int[] w : new int[][] {{FROM[0] - 1, FROM[2] - 1, x1, FROM[2] - 1}, {FROM[0] - 1, z1, x1, z1},
                {FROM[0] - 1, FROM[2], FROM[0] - 1, z1 - 1}, {x1, FROM[2], x1, z1 - 1}}) {
            server.command("fill " + w[0] + " " + FROM[1] + " " + w[1] + " " + w[2] + " " + (FROM[1] + WALL - 1) + " "
                    + w[3] + " stone");
        }
        // Every other cell of the first rows, and doors in the row between the halves.
        int cell = 0;
        for (String shape : SHAPES) {
            int x = FROM[0] + cell * 2 % WIDTH;
            int z = FROM[2] + cell * 2 / WIDTH % (LENGTH - CHANGED - 1);
            int y = FROM[1] + cell * 2 / WIDTH / (LENGTH - CHANGED - 1);
            set(server, x, y, z, shape);
            cell++;
        }
        for (int i = 0; i < DOORS.length; i++) {
            int x = FROM[0] + 1 + 3 * i;
            int z = FROM[2] + LENGTH - CHANGED - 1;
            set(server, x, FROM[1], z, "oak_door[half=lower," + DOORS[i] + "]");
            set(server, x, FROM[1] + 1, z, "oak_door[half=upper," + DOORS[i] + "]");
        }
        Thread.sleep(1000L);
    }

    private static void set(TestServer server, int x, int y, int z, String block) throws Exception {
        server.command("setblock " + x + " " + y + " " + z + " minecraft:" + block + " strict");
    }

    private static void flags(Violations v, Map<String, ModernWalker> walkers, List<String> problems,
                              StringBuilder report) {
        for (Map.Entry<String, ModernWalker> e : walkers.entrySet()) {
            ModernWalker w = e.getValue();
            Map<String, Integer> seen = v.byCheck(e.getKey());
            report.append("- ").append(e.getKey()).append(": ").append(w.walked()).append(" ticks i bevægelse, ")
                    .append(w.places()).append(" placeringer, ").append(w.digs()).append(" gravet, ")
                    .append(w.wentBack()).append(" gange sat tilbage af sin egen klient, ").append(w.cheated())
                    .append(" gange snydt: ").append(seen).append('\n');
            if (w.walked() < SECONDS * 5) {
                problems.add(e.getKey() + " hardly walked: " + w.walked() + " ticks");
            }
            boolean cheats = !e.getKey().startsWith("Legit");
            int phases = seen.entrySet().stream().filter(c -> c.getKey().startsWith("Phase"))
                    .mapToInt(Map.Entry::getValue).sum();
            if (cheats && phases < w.cheated() * CAUGHT) {
                problems.add(e.getKey() + " cheated " + w.cheated() + " times, flagged " + phases);
            }
            for (Violations.Entry f : v.of(e.getKey())) {
                if (!cheats && !UNLIKE_A_PLAYER.contains(f.check)) {
                    problems.add("legit client flagged: " + f.line);
                }
            }
        }
    }
}
