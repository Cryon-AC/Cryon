package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * What Cryon says a 1.21.11 client sees ({@code ClientBlocks}, docs/design/multi-server-version.md, phase 3) against
 * what it does see, cell by cell and tick by tick, on a real Paper 1.21.11: two clients with lag, one in survival and
 * one in creative, build and dig in the same region ({@link ModernBuilder}), while the server sets blocks itself, shows
 * blocks to one of them only, sends chunks again and cancels some of their clicks ({@code LiveHelper}'s
 * {@code liveblocks}). It may say that it does not know; it may never rule out what the client saw.
 * {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-blocks-report.md}.
 */
class LiveModernBlocksTest {

    private static final long SECONDS = Long.getLong("live.blocks.seconds", 60L);
    /** Four chunks meet in it; on the floor of the flat world. */
    private static final int[] FROM = {-258, -60, -258};
    private static final int[] SIZE = {5, 4, 5};
    private static final int CANCELLED_PERCENT = 15;
    private static final float DIG_SPEED = 4.0F;
    private static final int NAMED = 12;
    /** In so dense a mess; in play most blocks around a player stand still. */
    private static final double KNOWN = 0.6D;

    /** One client's comparison. */
    static final class Seen {
        long ticks;
        long cells;
        long known;
        long exact;
        /** Cells that were not what the server's world held in that tick. */
        long apart;
        final Map<String, Integer> wrong = new TreeMap<>();
    }

    @Test
    void whatTheClientSees() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        Path states = dir.resolve("modern-states.tsv").toAbsolutePath();
        Path said = dir.resolve("modern-blocks.txt").toAbsolutePath();
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Hvad en 1.21.11-klient ser, blok for blok (Paper 1.21.11)\n\n");
        Map<String, ModernBuilder> builders = new LinkedHashMap<>();
        long seed = Long.getLong("live.blocks.seed", 1L);
        builders.put("Survival", new ModernBuilder(false, DIG_SPEED, seed));
        builders.put("Creative", new ModernBuilder(true, DIG_SPEED, seed + 1));
        try (TestServer server = TestServer.modern(dir.resolve("server-modern-blocks"), cache, java, plugin)
                .jvmArg("-Dcryon.modernServer=true").jvmArg("-Dlive.spawn.y=-60")
                .helper(Paths.get(System.getProperty("live.helper")))) {
            server.start(LiveModernServerTest.NO_PHYSICS);
            server.command("livestates " + states);
            server.waitFor(Pattern.compile("LIVESTATES written"), 30);
            ModernWorld.States names = new ModernWorld.States(states);
            try (LagProxy near = new LagProxy(server.port, new LagProxy.Profile("near", 25, 10, 0.0D), seed);
                 LagProxy far = new LagProxy(server.port, new LagProxy.Profile("far", 90, 30, 0.5D), seed + 1)) {
                play(server, names, said, builders, new LagProxy[] {near, far}, problems, report);
            }
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() || l.contains("SEVERE") || l.contains("LIVEBLOCKS java")) {
                    problems.add("server log: " + l.trim());
                }
            }
            for (Map.Entry<String, ModernBuilder> e : builders.entrySet()) {
                Files.write(dir.resolve("modern-blocks-" + e.getKey() + ".txt"), e.getValue().log(), StandardCharsets.UTF_8);
            }
            Map<String, Seen> all = compare(names, said, builders, problems, report);
            for (Map.Entry<String, Seen> e : all.entrySet()) {
                Seen s = e.getValue();
                ModernBuilder b = builders.get(e.getKey());
                if (s.ticks < SECONDS * 15 || b.places() < SECONDS || b.digs() < SECONDS / 2 || s.apart == 0) {
                    problems.add(e.getKey() + " did too little: " + s.ticks + " ticks, " + b.places() + " places, "
                            + b.digs() + " digs, " + s.apart + " cells unlike the server's");
                }
                if (s.known < s.cells * KNOWN) {
                    problems.add(e.getKey() + ": only " + s.known + " of " + s.cells + " cells known");
                }
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-blocks-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void play(TestServer server, ModernWorld.States names, Path said, Map<String, ModernBuilder> builders,
                             LagProxy[] links, List<String> problems, StringBuilder report) throws Exception {
        // Each stands in a column of its own, where nothing is built.
        int[] columns = {FROM[0] + 1, FROM[2] + 2, FROM[0] + 3, FROM[2] + 2};
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, ModernBuilder> e : builders.entrySet()) {
            e.getValue().region(names, FROM[0], FROM[1], FROM[2], SIZE[0], SIZE[1], SIZE[2], columns);
            clients.add(new ModernClient("127.0.0.1", links[clients.size()].port, e.getKey(), e.getValue()));
        }
        Thread.sleep(5000L);
        server.command("gamerule block_drops false");
        for (int i = 0; i < clients.size(); i++) {
            String name = clients.get(i).name;
            server.command("gamemode " + name.toLowerCase(Locale.ROOT) + " " + name);
            server.command("effect give " + name + " minecraft:resistance infinite 255 true");
            server.command("attribute " + name + " minecraft:block_break_speed base set " + DIG_SPEED);
            server.command("tp " + name + " " + place(columns, i));
        }
        items(server, builders);
        Thread.sleep(3000L);
        server.command("liveblocks start " + said + " " + FROM[0] + " " + FROM[1] + " " + FROM[2] + " " + SIZE[0] + " "
                + SIZE[1] + " " + SIZE[2] + " " + CANCELLED_PERCENT + " 7 " + String.join(" ", builders.keySet()));
        server.waitFor(Pattern.compile("LIVEBLOCKS started"), 10);
        for (int part = 0; part < 2; part++) {
            for (ModernBuilder b : builders.values()) {
                b.on(true);
            }
            for (long s = 0; s < SECONDS / 2; s += 5) {
                Thread.sleep(5000L);
                items(server, builders);
            }
            if (part == 0) {
                // Out of sight of the region and back: the client drops its chunks, and gets them as they are by then.
                server.command("tp Survival 900.5 -60 900.5");
                Thread.sleep(3000L);
                server.command("tp Survival " + place(columns, 0));
                Thread.sleep(2000L);
            }
        }
        for (ModernBuilder b : builders.values()) {
            b.on(false);
        }
        Thread.sleep(1000L);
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
    }

    private static String place(int[] columns, int i) {
        return columns[2 * i] + 0.5D + " " + FROM[1] + " " + (columns[2 * i + 1] + 0.5D);
    }

    private static void items(TestServer server, Map<String, ModernBuilder> builders) throws Exception {
        for (String name : builders.keySet()) {
            server.command("item replace entity " + name + " hotbar.0 with diamond_pickaxe");
            for (int i = 0; i < ModernBuilder.ITEMS.length; i++) {
                server.command("item replace entity " + name + " hotbar." + (i + 1) + " with " + ModernBuilder.ITEMS[i] + " 64");
            }
        }
    }

    /** Every cell that {@code liveblocks} wrote down against what the clients saw: the wrong ones are problems. */
    static Map<String, Seen> compare(ModernWorld.States names, Path said, Map<String, ? extends ModernBuilder> builders,
                                     List<String> problems, StringBuilder report) throws Exception {
        Map<String, Seen> all = new LinkedHashMap<>();
        for (String name : builders.keySet()) {
            all.put(name, new Seen());
        }
        for (String line : Files.readAllLines(said, StandardCharsets.UTF_8)) {
            String[] parts = line.split(" ");
            Seen s = all.get(parts[0]);
            int[] saw = builders.get(parts[0]).seen().get(Integer.parseInt(parts[1]));
            if (saw == null) {
                continue;
            }
            s.ticks++;
            for (int i = 0; i < saw.length; i++) {
                String[] cell = parts[3 + i].split(",");
                int state = Integer.parseInt(cell[0]);
                int client = names.table(saw[i]);
                s.cells++;
                if (Integer.parseInt(cell[1]) != client) {
                    s.apart++;
                }
                if (state == BlockStates.UNKNOWN) {
                    continue;
                }
                s.known++;
                if (!BlockStates.twoStates(state)) {
                    s.exact++;
                }
                if (BlockStates.first(state) != client
                        && (!BlockStates.twoStates(state) || BlockStates.second(state) != client)) {
                    s.wrong.merge("cell " + i + " tick " + parts[1] + ": said " + state + ", saw " + client + " "
                            + names.name(saw[i]), 1, Integer::sum);
                }
            }
        }
        for (Map.Entry<String, Seen> e : all.entrySet()) {
            Seen s = e.getValue();
            ModernBuilder b = builders.get(e.getKey());
            report.append(String.format(Locale.ROOT, "- %s: %d ticks, %d placeringer, %d gravet, %d celler sammenlignet, "
                            + "%.2f %% anderledes end i serverens verden, %.1f %% kendt, %.1f %% præcist, %d forkert\n", e.getKey(),
                    s.ticks, b.places(), b.digs(), s.cells, 100.0D * s.apart / s.cells, 100.0D * s.known / s.cells,
                    100.0D * s.exact / s.cells, s.wrong.size()));
            int n = 0;
            for (String w : s.wrong.keySet()) {
                if (n++ < NAMED) {
                    problems.add(e.getKey() + ": " + w);
                }
            }
            if (s.wrong.size() > NAMED) {
                problems.add(e.getKey() + ": " + s.wrong.size() + " cells ruled out wrongly");
            }
        }
        return all;
    }
}
